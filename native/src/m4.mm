// metal189: Metal 4 command encoding for the engine (see m4.h).
#import "m4.h"
#import "m189.h"
#include <mutex>
#include <vector>
#include <algorithm>
#include <unordered_set>
#include <array>
#include <dispatch/dispatch.h>

using namespace m189;

static constexpr NSUInteger kTableBuffers = 31, kTableTextures = 32, kTableSamplers = 16;
static constexpr size_t kUploadBlock = 4u << 20;
static constexpr MTLStages kComputeStages = MTLStageDispatch | MTLStageBlit | MTLStageAccelerationStructure;

namespace {

id<MTLDevice> g_device = nil;
M4Queue* g_main = nil;
id<MTL4Compiler> g_compiler = nil;
id<MTLLibrary> g_defaultLibrary = nil;
NSMapTable<id<MTLFunction>, MTL4FunctionDescriptor*>* g_functions = nil;
std::mutex g_lock;   // the pools below and g_functions
std::vector<id<MTL4CommandAllocator>> g_freeAllocators;
std::vector<id<MTLBuffer>> g_freeUploads;
std::vector<id<MTLResidencySet>> g_freeSets;
std::vector<std::array<id<MTL4ArgumentTable>, 3>> g_freeTables;

id<MTL4CommandAllocator> takeAllocator() {
    std::lock_guard<std::mutex> lk(g_lock);
    if (!g_freeAllocators.empty()) {
        id<MTL4CommandAllocator> a = g_freeAllocators.back();
        g_freeAllocators.pop_back();
        [a reset];
        return a;
    }
    return [g_device newCommandAllocator];
}

id<MTLResidencySet> takeSet() {
    std::lock_guard<std::mutex> lk(g_lock);
    if (!g_freeSets.empty()) {
        id<MTLResidencySet> s = g_freeSets.back();
        g_freeSets.pop_back();
        return s;
    }
    MTLResidencySetDescriptor* d = [MTLResidencySetDescriptor new];
    d.label = @"metal189 frame";
    d.initialCapacity = 512;
    NSError* e = nil;
    return [g_device newResidencySetWithDescriptor:d error:&e];
}

id<MTL4ArgumentTable> newTable() {
    MTL4ArgumentTableDescriptor* d = [MTL4ArgumentTableDescriptor new];
    d.maxBufferBindCount = kTableBuffers;
    d.maxTextureBindCount = kTableTextures;
    d.maxSamplerStateBindCount = kTableSamplers;
    d.initializeBindings = YES;
    NSError* e = nil;
    return [g_device newArgumentTableWithDescriptor:d error:&e];
}

MTL4FunctionDescriptor* descriptorFor(id<MTLFunction> f) {
    if (!f) return nil;
    {
        std::lock_guard<std::mutex> lk(g_lock);
        MTL4FunctionDescriptor* d = [g_functions objectForKey:f];
        if (d) return d;
    }
    // made outside m4::function: by name from the engine's library
    MTL4LibraryFunctionDescriptor* lf = [MTL4LibraryFunctionDescriptor new];
    lf.library = g_defaultLibrary;
    lf.name = f.name;
    return lf;
}

} // namespace

// ---------------------------------------------------------------------------------------------

@interface M4Render ()
- (instancetype)initWithCmd:(M4Cmd*)cmd descriptor:(MTL4RenderPassDescriptor*)rp;
@end

@interface M4Compute ()
- (instancetype)initWithCmd:(M4Cmd*)cmd;
@end

@interface M4Queue ()
- (void)presenting:(id<CAMetalDrawable>)drawable;
@end

@interface M4Cmd ()
- (void)attachResidency;
- (void)completedWithError:(NSError*)error start:(double)start end:(double)end;
- (id<MTL4ArgumentTable>)table:(int)which;
- (id<MTLBuffer>)upload:(const void*)bytes length:(NSUInteger)length offset:(NSUInteger*)offset;
@end

@implementation M4Cmd {
@public
    M4Queue* _queue;                  // nil when wrapping someone else's command buffer
    id<MTL4CommandBuffer> _cb;
    id<MTL4CommandAllocator> _allocator;
    id<MTLResidencySet> _set;
    std::vector<id<MTLResidencySet>> _extraSets;
    std::array<id<MTL4ArgumentTable>, 3> _tables;   // vertex, fragment, compute (pooled)
    bool _haveTables;
    std::unordered_set<const void*> _seen;           // resources already in the residency set
    std::vector<id<MTLBuffer>> _uploads;
    id<MTLBuffer> _upload;
    size_t _uploadOffset;
    NSMutableArray<M4Handler>* _handlers;
    NSMutableArray<id<CAMetalDrawable>>* _drawables;
    dispatch_semaphore_t _done;
    bool _committed, _finished;
    MTLCommandBufferStatus _status;
    NSError* _error;
    double _gpuStart, _gpuEnd;
}

- (instancetype)initWithQueue:(M4Queue*)queue buffer:(id<MTL4CommandBuffer>)cb allocator:(id<MTL4CommandAllocator>)allocator {
    if ((self = [super init])) {
        _queue = queue;
        _cb = cb;
        _allocator = allocator;
        _set = takeSet();
        // attached now, ahead of anything encoded into the command buffer (MetalFX attaches its own
        // residency when it encodes); its contents are committed when the command buffer ends
        [_cb useResidencySet:_set];
        _handlers = [NSMutableArray new];
        _drawables = [NSMutableArray new];
        _done = dispatch_semaphore_create(0);
        _status = MTLCommandBufferStatusNotEnqueued;
    }
    return self;
}

- (id<MTL4CommandBuffer>)mtl { return _cb; }
- (MTLCommandBufferStatus)status { return _status; }
- (NSError*)error { return _error; }
- (double)GPUStartTime { return _gpuStart; }
- (double)GPUEndTime { return _gpuEnd; }

- (void)setLabel:(NSString*)label {
    _label = [label copy];
    if (_queue) _cb.label = label;
}

- (void)resident:(id)r {
    if (!r) return;
    // most bindings repeat within a frame: only the first sighting does the work below
    if (!_seen.insert((__bridge const void*)r).second) return;
    if ([r conformsToProtocol:@protocol(MTLTexture)]) {
        id<MTLTexture> t = r;
        if (t.isFramebufferOnly) return;          // drawables: the layer's residency set has them
        if (t.buffer) r = t.buffer;              // texture views of buffers
        else if (t.parentTexture) r = t.parentTexture;
    }
    if ([r conformsToProtocol:@protocol(MTLResource)]) {
        id<MTLHeap> heap = ((id<MTLResource>)r).heap;
        if (heap) r = heap;
    }
    if ([r conformsToProtocol:@protocol(MTLAllocation)]) [_set addAllocation:(id<MTLAllocation>)r];
}

- (id<MTL4ArgumentTable>)table:(int)which {
    if (!_haveTables) {
        _haveTables = true;
        std::lock_guard<std::mutex> lk(g_lock);
        if (!g_freeTables.empty()) {
            _tables = g_freeTables.back();
            g_freeTables.pop_back();
        }
    }
    if (!_tables[which]) _tables[which] = newTable();
    return _tables[which];
}

- (id<MTLBuffer>)upload:(const void*)bytes length:(NSUInteger)length offset:(NSUInteger*)offset {
    size_t aligned = (length + 255) & ~(size_t)255;
    if (!_upload || _uploadOffset + aligned > _upload.length) {
        id<MTLBuffer> b = nil;
        if (aligned <= kUploadBlock) {
            std::lock_guard<std::mutex> lk(g_lock);
            if (!g_freeUploads.empty()) {
                b = g_freeUploads.back();
                g_freeUploads.pop_back();
            }
        }
        if (!b) {
            b = [g_device newBufferWithLength:std::max(aligned, kUploadBlock)
                                      options:MTLResourceStorageModeShared | MTLResourceHazardTrackingModeUntracked];
            b.label = @"metal189 upload";
        }
        _uploads.push_back(b);
        [_set addAllocation:b];
        _upload = b;
        _uploadOffset = 0;
    }
    *offset = _uploadOffset;
    memcpy((uint8_t*)_upload.contents + _uploadOffset, bytes, length);
    _uploadOffset += aligned;
    return _upload;
}

- (M4Render*)renderCommandEncoderWithDescriptor:(MTLRenderPassDescriptor*)d {
    MTL4RenderPassDescriptor* rp = [MTL4RenderPassDescriptor new];
    NSUInteger w = d.renderTargetWidth, h = d.renderTargetHeight;
    auto size = [&](id<MTLTexture> t, NSUInteger level) {
        if (!t || (w && h)) return;
        w = std::max<NSUInteger>(t.width >> level, 1);
        h = std::max<NSUInteger>(t.height >> level, 1);
    };
    for (NSUInteger i = 0; i < 8; i++) {
        MTLRenderPassColorAttachmentDescriptor* c = d.colorAttachments[i];
        if (!c.texture) continue;
        rp.colorAttachments[i] = [c copy];
        [self resident:c.texture];
        if (c.resolveTexture) [self resident:c.resolveTexture];
        size(c.texture, c.level);
    }
    if (d.depthAttachment.texture) {
        rp.depthAttachment = [d.depthAttachment copy];
        [self resident:d.depthAttachment.texture];
        size(d.depthAttachment.texture, d.depthAttachment.level);
    }
    if (d.stencilAttachment.texture) {
        rp.stencilAttachment = [d.stencilAttachment copy];
        [self resident:d.stencilAttachment.texture];
        size(d.stencilAttachment.texture, d.stencilAttachment.level);
    }
    rp.renderTargetWidth = w;
    rp.renderTargetHeight = h;
    rp.renderTargetArrayLength = d.renderTargetArrayLength;
    rp.defaultRasterSampleCount = d.defaultRasterSampleCount;
    if (d.visibilityResultBuffer) {
        rp.visibilityResultBuffer = d.visibilityResultBuffer;
        [self resident:d.visibilityResultBuffer];
    }
    M4Render* r = [M4Render alloc];
    return [r initWithCmd:self descriptor:rp];
}

- (M4Compute*)computeCommandEncoder { return [[M4Compute alloc] initWithCmd:self]; }
- (M4Compute*)computeCommandEncoderWithDescriptor:(MTLComputePassDescriptor*)d { return [self computeCommandEncoder]; }
- (M4Compute*)blitCommandEncoder { return [self computeCommandEncoder]; }
- (M4Compute*)blitCommandEncoderWithDescriptor:(MTLBlitPassDescriptor*)d { return [self computeCommandEncoder]; }
- (M4Compute*)accelerationStructureCommandEncoder { return [self computeCommandEncoder]; }
- (M4Compute*)accelerationStructureCommandEncoderWithDescriptor:(MTLAccelerationStructurePassDescriptor*)d {
    return [self computeCommandEncoder];
}

- (void)useResidencySet:(id<MTLResidencySet>)set {
    for (id<MTLResidencySet> s : _extraSets) if (s == set) return;
    _extraSets.push_back(set);
    [_cb useResidencySet:set];
}

- (void)addCompletedHandler:(M4Handler)handler { [_handlers addObject:[handler copy]]; }

- (void)presentDrawable:(id<CAMetalDrawable>)drawable {
    if (drawable) [_drawables addObject:drawable];
}

// Attaches the residency this command buffer gathered (before it ends).
- (void)attachResidency {
    if (_finished) return;
    _finished = true;
    [_set commit];
}

// The GPU has run it: hand everything back and tell whoever waits.
- (void)completedWithError:(NSError*)error start:(double)start end:(double)end {
    _error = error;
    _status = error ? MTLCommandBufferStatusError : MTLCommandBufferStatusCompleted;
    _gpuStart = start;
    _gpuEnd = end;
    if (error) m189::log("command buffer %s: %s", _label ? _label.UTF8String : "", error.localizedDescription.UTF8String);
    for (M4Handler h in _handlers) h(self);
    [_handlers removeAllObjects];
    [_set removeAllAllocations];
    [_set commit];
    {
        std::lock_guard<std::mutex> lk(g_lock);
        for (id<MTLBuffer> b : _uploads) if (b.length == kUploadBlock) g_freeUploads.push_back(b);
        g_freeSets.push_back(_set);
        if (_allocator) g_freeAllocators.push_back(_allocator);
        if (_haveTables) g_freeTables.push_back(_tables);
    }
    _seen.clear();
    _haveTables = false;
    _uploads.clear();
    _upload = nil;
    _set = nil;
    _allocator = nil;
    _extraSets.clear();
    _tables = {};
    dispatch_semaphore_signal(_done);
}

- (void)commit {
    if (!_queue || _committed) return;
    _committed = true;
    [self attachResidency];
    [_cb endCommandBuffer];
    _status = MTLCommandBufferStatusCommitted;
    MTL4CommitOptions* options = [MTL4CommitOptions new];
    M4Cmd* me = self;
    [options addFeedbackHandler:^(id<MTL4CommitFeedback> fb) {
        [me completedWithError:fb.error start:fb.GPUStartTime end:fb.GPUEndTime];
    }];
    id<MTL4CommandQueue> q = _queue.mtl;
    for (id<CAMetalDrawable> d in _drawables) {
        [_queue presenting:d];
        [q waitForDrawable:d];
    }
    id<MTL4CommandBuffer> cbs[1] = {_cb};
    [q commit:cbs count:1 options:options];
    for (id<CAMetalDrawable> d in _drawables) [q signalDrawable:d];
    for (id<CAMetalDrawable> d in _drawables) [d present];
    [_drawables removeAllObjects];
}

// A fence updated once all work recorded so far has run, for work encoded by someone else
// (MetalFX waits for it before reading its inputs, and updates it when done).
- (id<MTLFence>)fence {
    static id<MTLFence> f = nil;
    if (!f) f = [g_device newFence];
    id<MTL4ComputeCommandEncoder> e = [_cb computeCommandEncoder];
    e.label = @"sync";
    [e barrierAfterQueueStages:MTLStageAll beforeStages:kComputeStages visibilityOptions:MTL4VisibilityOptionDevice];
    [e updateFence:f afterEncoderStages:kComputeStages];
    [e endEncoding];
    return f;
}

// Metal 4 runs command buffers in the order they are committed (the engine commits its
// prerequisite command buffers first).
- (void)enqueue {}

- (void)waitUntilCompleted {
    if (!_committed && _queue) return;
    dispatch_semaphore_wait(_done, DISPATCH_TIME_FOREVER);
    dispatch_semaphore_signal(_done);   // later waits return at once
}

@end

// ---------------------------------------------------------------------------------------------

@implementation M4Render {
    M4Cmd* _c;
    id<MTL4RenderCommandEncoder> _enc;
    id<MTL4ArgumentTable> _vt, _ft;
}

- (instancetype)initWithCmd:(M4Cmd*)cmd descriptor:(MTL4RenderPassDescriptor*)rp {
    if ((self = [super init])) {
        _c = cmd;
        _enc = [cmd.mtl renderCommandEncoderWithDescriptor:rp];
        // passes run in recording order, as with tracked resources
        [_enc barrierAfterQueueStages:MTLStageAll beforeStages:MTLStageVertex | MTLStageFragment
                    visibilityOptions:MTL4VisibilityOptionDevice];
        _vt = [cmd table:0];
        _ft = [cmd table:1];
        [_enc setArgumentTable:_vt atStages:MTLRenderStageVertex];
        [_enc setArgumentTable:_ft atStages:MTLRenderStageFragment];
    }
    return self;
}

- (void)setLabel:(NSString*)label {
    _label = [label copy];
    _enc.label = label;
}

- (void)setRenderPipelineState:(id<MTLRenderPipelineState>)pso { [_enc setRenderPipelineState:pso]; }
- (void)setDepthStencilState:(id<MTLDepthStencilState>)state { [_enc setDepthStencilState:state]; }
- (void)setCullMode:(MTLCullMode)mode { [_enc setCullMode:mode]; }
- (void)setFrontFacingWinding:(MTLWinding)winding { [_enc setFrontFacingWinding:winding]; }
- (void)setTriangleFillMode:(MTLTriangleFillMode)mode { [_enc setTriangleFillMode:mode]; }
- (void)setDepthBias:(float)bias slopeScale:(float)slope clamp:(float)clamp { [_enc setDepthBias:bias slopeScale:slope clamp:clamp]; }
- (void)setViewport:(MTLViewport)viewport { [_enc setViewport:viewport]; }
- (void)setScissorRect:(MTLScissorRect)rect { [_enc setScissorRect:rect]; }
- (void)setStencilReferenceValue:(uint32_t)value { [_enc setStencilReferenceValue:value]; }
- (void)setBlendColorRed:(float)r green:(float)g blue:(float)b alpha:(float)a { [_enc setBlendColorRed:r green:g blue:b alpha:a]; }

static void bindBuffer(M4Cmd* cmd, id<MTL4ArgumentTable> t, id<MTLBuffer> b, NSUInteger offset, NSUInteger index) {
    if (!b) return;
    [cmd resident:b];
    [t setAddress:b.gpuAddress + offset atIndex:index];
}

static void bindBytes(M4Cmd* cmd, id<MTL4ArgumentTable> t, const void* bytes, NSUInteger length, NSUInteger index) {
    NSUInteger off = 0;
    id<MTLBuffer> b = [cmd upload:bytes length:length offset:&off];
    [t setAddress:b.gpuAddress + off atIndex:index];
}

static void bindTexture(M4Cmd* cmd, id<MTL4ArgumentTable> t, id<MTLTexture> tex, NSUInteger index) {
    if (!tex) return;
    [cmd resident:tex];
    [t setTexture:tex.gpuResourceID atIndex:index];
}

- (void)setVertexBuffer:(id<MTLBuffer>)b offset:(NSUInteger)o atIndex:(NSUInteger)i { bindBuffer(_c, _vt, b, o, i); }
- (void)setVertexBytes:(const void*)p length:(NSUInteger)n atIndex:(NSUInteger)i { bindBytes(_c, _vt, p, n, i); }
- (void)setVertexTexture:(id<MTLTexture>)t atIndex:(NSUInteger)i { bindTexture(_c, _vt, t, i); }
- (void)setVertexSamplerState:(id<MTLSamplerState>)s atIndex:(NSUInteger)i { if (s) [_vt setSamplerState:s.gpuResourceID atIndex:i]; }
- (void)setFragmentBuffer:(id<MTLBuffer>)b offset:(NSUInteger)o atIndex:(NSUInteger)i { bindBuffer(_c, _ft, b, o, i); }
- (void)setFragmentBytes:(const void*)p length:(NSUInteger)n atIndex:(NSUInteger)i { bindBytes(_c, _ft, p, n, i); }
- (void)setFragmentTexture:(id<MTLTexture>)t atIndex:(NSUInteger)i { bindTexture(_c, _ft, t, i); }
- (void)setFragmentSamplerState:(id<MTLSamplerState>)s atIndex:(NSUInteger)i { if (s) [_ft setSamplerState:s.gpuResourceID atIndex:i]; }

- (void)setFragmentAccelerationStructure:(id<MTLAccelerationStructure>)as atBufferIndex:(NSUInteger)i {
    if (!as) return;
    [_c resident:as];
    [_ft setResource:as.gpuResourceID atBufferIndex:i];
}

- (void)useResources:(const id<MTLResource>[])resources count:(NSUInteger)count usage:(MTLResourceUsage)usage stages:(MTLRenderStages)stages {
    for (NSUInteger i = 0; i < count; i++) [_c resident:resources[i]];
}

- (void)useHeaps:(const id<MTLHeap>[])heaps count:(NSUInteger)count stages:(MTLRenderStages)stages {
    for (NSUInteger i = 0; i < count; i++) [_c resident:heaps[i]];
}

- (void)drawPrimitives:(MTLPrimitiveType)type vertexStart:(NSUInteger)start vertexCount:(NSUInteger)count {
    [_enc drawPrimitives:type vertexStart:start vertexCount:count];
}

- (void)drawPrimitives:(MTLPrimitiveType)type vertexStart:(NSUInteger)start vertexCount:(NSUInteger)count instanceCount:(NSUInteger)n {
    [_enc drawPrimitives:type vertexStart:start vertexCount:count instanceCount:n];
}

- (void)drawPrimitives:(MTLPrimitiveType)type vertexStart:(NSUInteger)start vertexCount:(NSUInteger)count instanceCount:(NSUInteger)n
          baseInstance:(NSUInteger)base {
    [_enc drawPrimitives:type vertexStart:start vertexCount:count instanceCount:n baseInstance:base];
}

- (void)drawPrimitives:(MTLPrimitiveType)type indirectBuffer:(id<MTLBuffer>)buffer indirectBufferOffset:(NSUInteger)offset {
    [_c resident:buffer];
    [_enc drawPrimitives:type indirectBuffer:buffer.gpuAddress + offset];
}

- (void)drawIndexedPrimitives:(MTLPrimitiveType)type indexCount:(NSUInteger)count indexType:(MTLIndexType)it
                  indexBuffer:(id<MTLBuffer>)ib indexBufferOffset:(NSUInteger)off {
    [self drawIndexedPrimitives:type indexCount:count indexType:it indexBuffer:ib indexBufferOffset:off instanceCount:1 baseVertex:0
                   baseInstance:0];
}

- (void)drawIndexedPrimitives:(MTLPrimitiveType)type indexCount:(NSUInteger)count indexType:(MTLIndexType)it
                  indexBuffer:(id<MTLBuffer>)ib indexBufferOffset:(NSUInteger)off instanceCount:(NSUInteger)n {
    [self drawIndexedPrimitives:type indexCount:count indexType:it indexBuffer:ib indexBufferOffset:off instanceCount:n baseVertex:0
                   baseInstance:0];
}

- (void)drawIndexedPrimitives:(MTLPrimitiveType)type indexCount:(NSUInteger)count indexType:(MTLIndexType)it
                  indexBuffer:(id<MTLBuffer>)ib indexBufferOffset:(NSUInteger)off instanceCount:(NSUInteger)n
                   baseVertex:(NSInteger)baseVertex baseInstance:(NSUInteger)baseInstance {
    [_c resident:ib];
    [_enc drawIndexedPrimitives:type indexCount:count indexType:it indexBuffer:ib.gpuAddress + off indexBufferLength:ib.length - off
                  instanceCount:n baseVertex:baseVertex baseInstance:baseInstance];
}

- (void)drawIndexedPrimitives:(MTLPrimitiveType)type indexType:(MTLIndexType)it indexBuffer:(id<MTLBuffer>)ib
            indexBufferOffset:(NSUInteger)off indirectBuffer:(id<MTLBuffer>)indirect indirectBufferOffset:(NSUInteger)ioff {
    [_c resident:ib];
    [_c resident:indirect];
    [_enc drawIndexedPrimitives:type indexType:it indexBuffer:ib.gpuAddress + off indexBufferLength:ib.length - off
                 indirectBuffer:indirect.gpuAddress + ioff];
}

- (void)pushDebugGroup:(NSString*)name { [_enc pushDebugGroup:name]; }
- (void)popDebugGroup { [_enc popDebugGroup]; }

- (void)endEncoding {
    [_enc endEncoding];
    _enc = nil;
}
@end

// ---------------------------------------------------------------------------------------------

@implementation M4Compute {
    M4Cmd* _c;
    id<MTL4ComputeCommandEncoder> _enc;
    id<MTL4ArgumentTable> _t;
    bool _hasWork;
}

- (instancetype)initWithCmd:(M4Cmd*)cmd {
    if ((self = [super init])) {
        _c = cmd;
        _enc = [cmd.mtl computeCommandEncoder];
        [_enc barrierAfterQueueStages:MTLStageAll beforeStages:kComputeStages visibilityOptions:MTL4VisibilityOptionDevice];
        _t = [cmd table:2];
        [_enc setArgumentTable:_t];
    }
    return self;
}

- (void)setLabel:(NSString*)label {
    _label = [label copy];
    _enc.label = label;
}

// Work in one encoder runs in order, as it did with tracked resources.
- (void)work {
    if (_hasWork)
        [_enc barrierAfterEncoderStages:kComputeStages beforeEncoderStages:kComputeStages visibilityOptions:MTL4VisibilityOptionDevice];
    _hasWork = true;
}

- (void)setComputePipelineState:(id<MTLComputePipelineState>)pso { [_enc setComputePipelineState:pso]; }
- (void)setBuffer:(id<MTLBuffer>)b offset:(NSUInteger)o atIndex:(NSUInteger)i { bindBuffer(_c, _t, b, o, i); }
- (void)setBytes:(const void*)p length:(NSUInteger)n atIndex:(NSUInteger)i { bindBytes(_c, _t, p, n, i); }
- (void)setTexture:(id<MTLTexture>)t atIndex:(NSUInteger)i { bindTexture(_c, _t, t, i); }
- (void)setSamplerState:(id<MTLSamplerState>)s atIndex:(NSUInteger)i { if (s) [_t setSamplerState:s.gpuResourceID atIndex:i]; }

- (void)setAccelerationStructure:(id<MTLAccelerationStructure>)as atBufferIndex:(NSUInteger)i {
    if (!as) return;
    [_c resident:as];
    [_t setResource:as.gpuResourceID atBufferIndex:i];
}

- (void)useResources:(const id<MTLResource>[])resources count:(NSUInteger)count usage:(MTLResourceUsage)usage {
    for (NSUInteger i = 0; i < count; i++) [_c resident:resources[i]];
}

- (void)useResource:(id<MTLResource>)resource usage:(MTLResourceUsage)usage { [_c resident:resource]; }

- (void)memoryBarrierWithScope:(MTLBarrierScope)scope {
    [_enc barrierAfterEncoderStages:kComputeStages beforeEncoderStages:kComputeStages visibilityOptions:MTL4VisibilityOptionDevice];
}

- (void)dispatchThreads:(MTLSize)threads threadsPerThreadgroup:(MTLSize)perGroup {
    [self work];
    [_enc dispatchThreads:threads threadsPerThreadgroup:perGroup];
}

- (void)dispatchThreadgroups:(MTLSize)groups threadsPerThreadgroup:(MTLSize)perGroup {
    [self work];
    [_enc dispatchThreadgroups:groups threadsPerThreadgroup:perGroup];
}

- (void)copyFromTexture:(id<MTLTexture>)src sourceSlice:(NSUInteger)ss sourceLevel:(NSUInteger)sl toTexture:(id<MTLTexture>)dst
       destinationSlice:(NSUInteger)ds destinationLevel:(NSUInteger)dl sliceCount:(NSUInteger)slices levelCount:(NSUInteger)levels {
    [self work];
    [_c resident:src];
    [_c resident:dst];
    [_enc copyFromTexture:src sourceSlice:ss sourceLevel:sl toTexture:dst destinationSlice:ds destinationLevel:dl sliceCount:slices
               levelCount:levels];
}

- (void)copyFromTexture:(id<MTLTexture>)src sourceSlice:(NSUInteger)ss sourceLevel:(NSUInteger)sl sourceOrigin:(MTLOrigin)so
             sourceSize:(MTLSize)size toTexture:(id<MTLTexture>)dst destinationSlice:(NSUInteger)ds destinationLevel:(NSUInteger)dl
      destinationOrigin:(MTLOrigin)dorig {
    [self work];
    [_c resident:src];
    [_c resident:dst];
    [_enc copyFromTexture:src sourceSlice:ss sourceLevel:sl sourceOrigin:so sourceSize:size toTexture:dst destinationSlice:ds
         destinationLevel:dl destinationOrigin:dorig];
}

- (void)copyFromTexture:(id<MTLTexture>)src toTexture:(id<MTLTexture>)dst {
    [self work];
    [_c resident:src];
    [_c resident:dst];
    [_enc copyFromTexture:src toTexture:dst];
}

- (void)copyFromTexture:(id<MTLTexture>)src sourceSlice:(NSUInteger)ss sourceLevel:(NSUInteger)sl sourceOrigin:(MTLOrigin)so
             sourceSize:(MTLSize)size toBuffer:(id<MTLBuffer>)dst destinationOffset:(NSUInteger)off
 destinationBytesPerRow:(NSUInteger)bpr destinationBytesPerImage:(NSUInteger)bpi {
    [self copyFromTexture:src sourceSlice:ss sourceLevel:sl sourceOrigin:so sourceSize:size toBuffer:dst destinationOffset:off
   destinationBytesPerRow:bpr destinationBytesPerImage:bpi options:MTLBlitOptionNone];
}

- (void)copyFromTexture:(id<MTLTexture>)src sourceSlice:(NSUInteger)ss sourceLevel:(NSUInteger)sl sourceOrigin:(MTLOrigin)so
             sourceSize:(MTLSize)size toBuffer:(id<MTLBuffer>)dst destinationOffset:(NSUInteger)off
 destinationBytesPerRow:(NSUInteger)bpr destinationBytesPerImage:(NSUInteger)bpi options:(MTLBlitOption)options {
    [self work];
    [_c resident:src];
    [_c resident:dst];
    [_enc copyFromTexture:src sourceSlice:ss sourceLevel:sl sourceOrigin:so sourceSize:size toBuffer:dst destinationOffset:off
   destinationBytesPerRow:bpr destinationBytesPerImage:bpi options:options];
}

- (void)copyFromBuffer:(id<MTLBuffer>)src sourceOffset:(NSUInteger)so toBuffer:(id<MTLBuffer>)dst destinationOffset:(NSUInteger)doff
                  size:(NSUInteger)size {
    [self work];
    [_c resident:src];
    [_c resident:dst];
    [_enc copyFromBuffer:src sourceOffset:so toBuffer:dst destinationOffset:doff size:size];
}

- (void)copyFromBuffer:(id<MTLBuffer>)src sourceOffset:(NSUInteger)so sourceBytesPerRow:(NSUInteger)bpr
   sourceBytesPerImage:(NSUInteger)bpi sourceSize:(MTLSize)size toTexture:(id<MTLTexture>)dst destinationSlice:(NSUInteger)ds
      destinationLevel:(NSUInteger)dl destinationOrigin:(MTLOrigin)dorig {
    [self work];
    [_c resident:src];
    [_c resident:dst];
    [_enc copyFromBuffer:src sourceOffset:so sourceBytesPerRow:bpr sourceBytesPerImage:bpi sourceSize:size toTexture:dst
        destinationSlice:ds destinationLevel:dl destinationOrigin:dorig];
}

- (void)fillBuffer:(id<MTLBuffer>)buffer range:(NSRange)range value:(uint8_t)value {
    [self work];
    [_c resident:buffer];
    [_enc fillBuffer:buffer range:range value:value];
}

- (void)generateMipmapsForTexture:(id<MTLTexture>)texture {
    [self work];
    [_c resident:texture];
    [_enc generateMipmapsForTexture:texture];
}

- (void)buildAccelerationStructure:(id<MTLAccelerationStructure>)as descriptor:(MTL4AccelerationStructureDescriptor*)descriptor
                     scratchBuffer:(id<MTLBuffer>)scratch scratchBufferOffset:(NSUInteger)offset {
    [self work];
    [_c resident:as];
    [_c resident:scratch];
    [_enc buildAccelerationStructure:as descriptor:descriptor
                       scratchBuffer:MTL4BufferRangeMake(scratch.gpuAddress + offset, scratch.length - offset)];
}

- (void)refitAccelerationStructure:(id<MTLAccelerationStructure>)src descriptor:(MTL4AccelerationStructureDescriptor*)descriptor
                       destination:(id<MTLAccelerationStructure>)dst scratchBuffer:(id<MTLBuffer>)scratch
               scratchBufferOffset:(NSUInteger)offset {
    [self work];
    [_c resident:src];
    if (dst) [_c resident:dst];
    if (scratch) [_c resident:scratch];
    [_enc refitAccelerationStructure:src descriptor:descriptor destination:dst
                       scratchBuffer:scratch ? MTL4BufferRangeMake(scratch.gpuAddress + offset, scratch.length - offset) : MTL4BufferRange()];
}

- (void)pushDebugGroup:(NSString*)name { [_enc pushDebugGroup:name]; }
- (void)popDebugGroup { [_enc popDebugGroup]; }

- (void)endEncoding {
    [_enc endEncoding];
    _enc = nil;
}
@end

// ---------------------------------------------------------------------------------------------

@implementation M4Queue {
    id<MTL4CommandQueue> _q;
    NSHashTable* _layers;   // layers whose drawables this queue has presented
}

// A layer's drawables are resident through the layer's own residency set.
- (void)presenting:(id<CAMetalDrawable>)drawable {
    CAMetalLayer* layer = drawable.layer;
    if (!layer) return;
    if (!_layers) _layers = [NSHashTable weakObjectsHashTable];
    if ([_layers containsObject:layer]) return;
    [_layers addObject:layer];
    [_q addResidencySet:layer.residencySet];
}

- (instancetype)initWithQueue:(id<MTL4CommandQueue>)q {
    if ((self = [super init])) _q = q;
    return self;
}

- (id<MTL4CommandQueue>)mtl { return _q; }

- (M4Cmd*)commandBuffer {
    id<MTL4CommandAllocator> a = takeAllocator();
    id<MTL4CommandBuffer> cb = [g_device newCommandBuffer];
    [cb beginCommandBufferWithAllocator:a];
    return [[M4Cmd alloc] initWithQueue:self buffer:cb allocator:a];
}
@end

// ---------------------------------------------------------------------------------------------

namespace m189::m4 {

bool init(id<MTLDevice> device, id<MTL4CommandQueue> queue, id<MTL4Compiler> compiler) {
    if (g_device) return true;
    if (![device supportsFamily:MTLGPUFamilyMetal4]) {
        log("this GPU does not support Metal 4");
        return false;
    }
    g_device = device;
    NSError* e = nil;
    if (!queue) {
        MTL4CommandQueueDescriptor* qd = [MTL4CommandQueueDescriptor new];
        qd.label = @"metal189";
        queue = [device newMTL4CommandQueueWithDescriptor:qd error:&e];
    }
    if (!compiler) {
        MTL4CompilerDescriptor* cd = [MTL4CompilerDescriptor new];
        cd.label = @"metal189 engine";
        compiler = [device newCompilerWithDescriptor:cd error:&e];
    }
    if (!queue || !compiler) {
        log("cannot set up Metal 4: %s", e ? e.localizedDescription.UTF8String : "?");
        return false;
    }
    g_main = [[M4Queue alloc] initWithQueue:queue];
    g_compiler = compiler;
    g_functions = [NSMapTable mapTableWithKeyOptions:NSPointerFunctionsWeakMemory | NSPointerFunctionsObjectPointerPersonality
                                        valueOptions:NSPointerFunctionsStrongMemory];
    return true;
}

void setDefaultLibrary(id<MTLLibrary> lib) { g_defaultLibrary = lib; }

M4Queue* mainQueue() { return g_main; }

M4Queue* newQueue(NSString* label) {
    MTL4CommandQueueDescriptor* qd = [MTL4CommandQueueDescriptor new];
    qd.label = label;
    NSError* e = nil;
    return [[M4Queue alloc] initWithQueue:[g_device newMTL4CommandQueueWithDescriptor:qd error:&e]];
}

id<MTL4Compiler> compiler() { return g_compiler; }

M4Cmd* wrap(id<MTL4CommandBuffer> cb) { return [[M4Cmd alloc] initWithQueue:nil buffer:cb allocator:nil]; }

void finish(M4Cmd* cmd) { [cmd attachResidency]; }

void completed(M4Cmd* cmd) { [cmd completedWithError:nil start:0 end:0]; }

id<MTLFunction> function(id<MTLLibrary> lib, NSString* name, MTLFunctionConstantValues* constants, NSError** err) {
    // The key must be unique per name and constants: libraries hand out one object per name for
    // plain newFunctionWithName:, so specialized variants would share it. Specialized functions are
    // distinct per set of constants (and the same set may share one: it maps to the same descriptor).
    id<MTLFunction> f = constants ? [lib newFunctionWithName:name constantValues:constants error:err] : [lib newFunctionWithName:name];
    if (!f) {
        if (err && !*err) *err = [NSError errorWithDomain:@"metal189" code:1
                                        userInfo:@{NSLocalizedDescriptionKey: [NSString stringWithFormat:@"no function %@", name]}];
        return nil;
    }
    MTL4LibraryFunctionDescriptor* lf = [MTL4LibraryFunctionDescriptor new];
    lf.library = lib;
    lf.name = name;
    MTL4FunctionDescriptor* d = lf;
    if (constants) {
        MTL4SpecializedFunctionDescriptor* s = [MTL4SpecializedFunctionDescriptor new];
        s.functionDescriptor = lf;
        s.constantValues = constants;
        d = s;
    }
    std::lock_guard<std::mutex> lk(g_lock);
    [g_functions setObject:d forKey:f];
    return f;
}

id<MTLRenderPipelineState> renderPipeline(MTLRenderPipelineDescriptor* d, NSError** err) {
    MTL4RenderPipelineDescriptor* p = [MTL4RenderPipelineDescriptor new];
    p.label = d.label;
    p.vertexFunctionDescriptor = descriptorFor(d.vertexFunction);
    if (d.fragmentFunction) p.fragmentFunctionDescriptor = descriptorFor(d.fragmentFunction);
    if (d.vertexDescriptor) p.vertexDescriptor = d.vertexDescriptor;
    p.rasterSampleCount = d.rasterSampleCount;
    p.alphaToCoverageState = d.alphaToCoverageEnabled ? MTL4AlphaToCoverageStateEnabled : MTL4AlphaToCoverageStateDisabled;
    p.rasterizationEnabled = d.rasterizationEnabled;
    p.inputPrimitiveTopology = d.inputPrimitiveTopology;
    for (NSUInteger i = 0; i < 8; i++) {
        MTLRenderPipelineColorAttachmentDescriptor* c = d.colorAttachments[i];
        if (c.pixelFormat == MTLPixelFormatInvalid) continue;
        MTL4RenderPipelineColorAttachmentDescriptor* o = p.colorAttachments[i];
        o.pixelFormat = c.pixelFormat;
        o.writeMask = c.writeMask;
        o.blendingState = c.blendingEnabled ? MTL4BlendStateEnabled : MTL4BlendStateDisabled;
        o.sourceRGBBlendFactor = c.sourceRGBBlendFactor;
        o.destinationRGBBlendFactor = c.destinationRGBBlendFactor;
        o.rgbBlendOperation = c.rgbBlendOperation;
        o.sourceAlphaBlendFactor = c.sourceAlphaBlendFactor;
        o.destinationAlphaBlendFactor = c.destinationAlphaBlendFactor;
        o.alphaBlendOperation = c.alphaBlendOperation;
    }
    return [g_compiler newRenderPipelineStateWithDescriptor:p compilerTaskOptions:nil error:err];
}

id<MTLComputePipelineState> computePipeline(id<MTLFunction> f, NSError** err) {
    MTL4ComputePipelineDescriptor* p = [MTL4ComputePipelineDescriptor new];
    p.computeFunctionDescriptor = descriptorFor(f);
    p.label = f.name;
    return [g_compiler newComputePipelineStateWithDescriptor:p compilerTaskOptions:nil error:err];
}

id<MTLSamplerState> sampler(MTLSamplerDescriptor* d) {
    d.supportArgumentBuffers = YES;   // bound through argument tables by resource id
    return [g_device newSamplerStateWithDescriptor:d];
}

} // namespace m189::m4
