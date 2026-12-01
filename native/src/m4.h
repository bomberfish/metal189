// metal189: Metal 4 command encoding for the engine.
//
// The engine records its passes with the calls it was written against (setVertexBuffer:...,
// setFragmentTexture:..., drawIndexedPrimitives:...), and these classes encode them with
// Metal 4: MTL4 command buffers and encoders, argument tables (one per stage) holding buffer
// addresses and resource ids, an upload ring for small per-draw data, and pipelines built by
// an MTL4Compiler.
//
// Hazards and residency, which Metal 4 leaves to the app:
// * each encoder starts with a barrier against all earlier work on the queue, and work inside
//   a compute encoder (dispatches, copies, acceleration structure builds) is separated by
//   encoder barriers, so passes run in recording order as they did with tracked resources;
// * every resource a command buffer binds, draws into, copies or is told to use goes into that
//   command buffer's residency set, which also keeps it alive until the GPU has finished.
#pragma once
#ifdef __OBJC__
#import <Metal/Metal.h>
#import <QuartzCore/CAMetalLayer.h>

@class M4Cmd;
typedef void (^M4Handler)(M4Cmd* _Nonnull cb);

NS_ASSUME_NONNULL_BEGIN

@interface M4Render : NSObject
@property (nonatomic, copy, nullable) NSString* label;
- (void)setRenderPipelineState:(id<MTLRenderPipelineState>)pso;
- (void)setDepthStencilState:(nullable id<MTLDepthStencilState>)state;
- (void)setCullMode:(MTLCullMode)mode;
- (void)setFrontFacingWinding:(MTLWinding)winding;
- (void)setTriangleFillMode:(MTLTriangleFillMode)mode;
- (void)setDepthBias:(float)bias slopeScale:(float)slope clamp:(float)clamp;
- (void)setViewport:(MTLViewport)viewport;
- (void)setScissorRect:(MTLScissorRect)rect;
- (void)setStencilReferenceValue:(uint32_t)value;
- (void)setBlendColorRed:(float)r green:(float)g blue:(float)b alpha:(float)a;
- (void)setVertexBuffer:(nullable id<MTLBuffer>)buffer offset:(NSUInteger)offset atIndex:(NSUInteger)index;
- (void)setVertexBytes:(const void*)bytes length:(NSUInteger)length atIndex:(NSUInteger)index;
- (void)setVertexTexture:(nullable id<MTLTexture>)texture atIndex:(NSUInteger)index;
- (void)setVertexSamplerState:(nullable id<MTLSamplerState>)sampler atIndex:(NSUInteger)index;
- (void)setFragmentBuffer:(nullable id<MTLBuffer>)buffer offset:(NSUInteger)offset atIndex:(NSUInteger)index;
- (void)setFragmentBytes:(const void*)bytes length:(NSUInteger)length atIndex:(NSUInteger)index;
- (void)setFragmentTexture:(nullable id<MTLTexture>)texture atIndex:(NSUInteger)index;
- (void)setFragmentSamplerState:(nullable id<MTLSamplerState>)sampler atIndex:(NSUInteger)index;
- (void)setFragmentAccelerationStructure:(nullable id<MTLAccelerationStructure>)as atBufferIndex:(NSUInteger)index;
- (void)useResources:(const id<MTLResource> _Nonnull[_Nonnull])resources count:(NSUInteger)count usage:(MTLResourceUsage)usage
              stages:(MTLRenderStages)stages;
- (void)useHeaps:(const id<MTLHeap> _Nonnull[_Nonnull])heaps count:(NSUInteger)count stages:(MTLRenderStages)stages;
- (void)drawPrimitives:(MTLPrimitiveType)type vertexStart:(NSUInteger)start vertexCount:(NSUInteger)count;
- (void)drawPrimitives:(MTLPrimitiveType)type vertexStart:(NSUInteger)start vertexCount:(NSUInteger)count
         instanceCount:(NSUInteger)instances;
- (void)drawPrimitives:(MTLPrimitiveType)type vertexStart:(NSUInteger)start vertexCount:(NSUInteger)count
         instanceCount:(NSUInteger)instances baseInstance:(NSUInteger)baseInstance;
- (void)drawPrimitives:(MTLPrimitiveType)type indirectBuffer:(id<MTLBuffer>)buffer indirectBufferOffset:(NSUInteger)offset;
- (void)drawIndexedPrimitives:(MTLPrimitiveType)type indexCount:(NSUInteger)count indexType:(MTLIndexType)indexType
                  indexBuffer:(id<MTLBuffer>)indexBuffer indexBufferOffset:(NSUInteger)offset;
- (void)drawIndexedPrimitives:(MTLPrimitiveType)type indexCount:(NSUInteger)count indexType:(MTLIndexType)indexType
                  indexBuffer:(id<MTLBuffer>)indexBuffer indexBufferOffset:(NSUInteger)offset instanceCount:(NSUInteger)instances;
- (void)drawIndexedPrimitives:(MTLPrimitiveType)type indexCount:(NSUInteger)count indexType:(MTLIndexType)indexType
                  indexBuffer:(id<MTLBuffer>)indexBuffer indexBufferOffset:(NSUInteger)offset instanceCount:(NSUInteger)instances
                   baseVertex:(NSInteger)baseVertex baseInstance:(NSUInteger)baseInstance;
- (void)drawIndexedPrimitives:(MTLPrimitiveType)type indexType:(MTLIndexType)indexType indexBuffer:(id<MTLBuffer>)indexBuffer
            indexBufferOffset:(NSUInteger)offset indirectBuffer:(id<MTLBuffer>)indirect indirectBufferOffset:(NSUInteger)indirectOffset;
- (void)pushDebugGroup:(NSString*)name;
- (void)popDebugGroup;
- (void)endEncoding;
@end

@interface M4Compute : NSObject
@property (nonatomic, copy, nullable) NSString* label;
- (void)setComputePipelineState:(id<MTLComputePipelineState>)pso;
- (void)setBuffer:(nullable id<MTLBuffer>)buffer offset:(NSUInteger)offset atIndex:(NSUInteger)index;
- (void)setBytes:(const void*)bytes length:(NSUInteger)length atIndex:(NSUInteger)index;
- (void)setTexture:(nullable id<MTLTexture>)texture atIndex:(NSUInteger)index;
- (void)setSamplerState:(nullable id<MTLSamplerState>)sampler atIndex:(NSUInteger)index;
- (void)setAccelerationStructure:(nullable id<MTLAccelerationStructure>)as atBufferIndex:(NSUInteger)index;
- (void)useResources:(const id<MTLResource> _Nonnull[_Nonnull])resources count:(NSUInteger)count usage:(MTLResourceUsage)usage;
- (void)useResource:(id<MTLResource>)resource usage:(MTLResourceUsage)usage;
- (void)memoryBarrierWithScope:(MTLBarrierScope)scope;
- (void)dispatchThreads:(MTLSize)threads threadsPerThreadgroup:(MTLSize)perGroup;
- (void)dispatchThreadgroups:(MTLSize)groups threadsPerThreadgroup:(MTLSize)perGroup;
- (void)copyFromTexture:(id<MTLTexture>)src sourceSlice:(NSUInteger)ss sourceLevel:(NSUInteger)sl toTexture:(id<MTLTexture>)dst
       destinationSlice:(NSUInteger)ds destinationLevel:(NSUInteger)dl sliceCount:(NSUInteger)slices levelCount:(NSUInteger)levels;
- (void)copyFromTexture:(id<MTLTexture>)src sourceSlice:(NSUInteger)ss sourceLevel:(NSUInteger)sl sourceOrigin:(MTLOrigin)so
             sourceSize:(MTLSize)size toTexture:(id<MTLTexture>)dst destinationSlice:(NSUInteger)ds destinationLevel:(NSUInteger)dl
      destinationOrigin:(MTLOrigin)dorig;
- (void)copyFromTexture:(id<MTLTexture>)src toTexture:(id<MTLTexture>)dst;
- (void)copyFromTexture:(id<MTLTexture>)src sourceSlice:(NSUInteger)ss sourceLevel:(NSUInteger)sl sourceOrigin:(MTLOrigin)so
             sourceSize:(MTLSize)size toBuffer:(id<MTLBuffer>)dst destinationOffset:(NSUInteger)off
 destinationBytesPerRow:(NSUInteger)bpr destinationBytesPerImage:(NSUInteger)bpi;
- (void)copyFromTexture:(id<MTLTexture>)src sourceSlice:(NSUInteger)ss sourceLevel:(NSUInteger)sl sourceOrigin:(MTLOrigin)so
             sourceSize:(MTLSize)size toBuffer:(id<MTLBuffer>)dst destinationOffset:(NSUInteger)off
 destinationBytesPerRow:(NSUInteger)bpr destinationBytesPerImage:(NSUInteger)bpi options:(MTLBlitOption)options;
- (void)copyFromBuffer:(id<MTLBuffer>)src sourceOffset:(NSUInteger)so toBuffer:(id<MTLBuffer>)dst destinationOffset:(NSUInteger)doff
                  size:(NSUInteger)size;
- (void)copyFromBuffer:(id<MTLBuffer>)src sourceOffset:(NSUInteger)so sourceBytesPerRow:(NSUInteger)bpr
   sourceBytesPerImage:(NSUInteger)bpi sourceSize:(MTLSize)size toTexture:(id<MTLTexture>)dst destinationSlice:(NSUInteger)ds
      destinationLevel:(NSUInteger)dl destinationOrigin:(MTLOrigin)dorig;
- (void)fillBuffer:(id<MTLBuffer>)buffer range:(NSRange)range value:(uint8_t)value;
- (void)generateMipmapsForTexture:(id<MTLTexture>)texture;
- (void)buildAccelerationStructure:(id<MTLAccelerationStructure>)as descriptor:(MTL4AccelerationStructureDescriptor*)descriptor
                     scratchBuffer:(id<MTLBuffer>)scratch scratchBufferOffset:(NSUInteger)offset;
- (void)refitAccelerationStructure:(id<MTLAccelerationStructure>)src descriptor:(MTL4AccelerationStructureDescriptor*)descriptor
                       destination:(nullable id<MTLAccelerationStructure>)dst scratchBuffer:(nullable id<MTLBuffer>)scratch
               scratchBufferOffset:(NSUInteger)offset;
- (void)pushDebugGroup:(NSString*)name;
- (void)popDebugGroup;
- (void)endEncoding;
@end

@interface M4Cmd : NSObject
@property (nonatomic, copy, nullable) NSString* label;
@property (nonatomic, readonly) id<MTL4CommandBuffer> mtl;
@property (nonatomic, readonly) MTLCommandBufferStatus status;
@property (nonatomic, readonly, nullable) NSError* error;
@property (nonatomic, readonly) double GPUStartTime;
@property (nonatomic, readonly) double GPUEndTime;
- (M4Render*)renderCommandEncoderWithDescriptor:(MTLRenderPassDescriptor*)descriptor;
- (M4Compute*)computeCommandEncoder;
- (M4Compute*)computeCommandEncoderWithDescriptor:(MTLComputePassDescriptor*)descriptor;
- (M4Compute*)blitCommandEncoder;
- (M4Compute*)blitCommandEncoderWithDescriptor:(MTLBlitPassDescriptor*)descriptor;
- (M4Compute*)accelerationStructureCommandEncoder;
- (M4Compute*)accelerationStructureCommandEncoderWithDescriptor:(MTLAccelerationStructurePassDescriptor*)descriptor;
- (void)useResidencySet:(id<MTLResidencySet>)set;
- (void)addCompletedHandler:(M4Handler)handler;
- (void)presentDrawable:(id<CAMetalDrawable>)drawable;
- (void)commit;
- (void)enqueue;
/** A fence signalled once all work recorded so far has run (for MetalFX, which waits on it). */
- (id<MTLFence>)fence;
- (void)waitUntilCompleted;
/** Keeps `resource` resident (and alive) for this command buffer. */
- (void)resident:(nullable id)resource;
@end

@interface M4Queue : NSObject
@property (nonatomic, readonly) id<MTL4CommandQueue> mtl;
- (M4Cmd*)commandBuffer;
@end

NS_ASSUME_NONNULL_END

namespace m189::m4 {
// Sets up Metal 4 on `device`; `queue` is the engine's main queue (made here when nil).
bool init(id<MTLDevice> _Nonnull device, id<MTL4CommandQueue> _Nullable queue, id<MTL4Compiler> _Nullable compiler);
M4Queue* _Nonnull mainQueue();
M4Queue* _Nonnull newQueue(NSString* _Nonnull label);
id<MTL4Compiler> _Nonnull compiler();
// Encodes into a command buffer someone else begins and commits (the Fabric backend's frame):
// call m4::finish on it before it ends, and m4::completed once the GPU has run it.
M4Cmd* _Nonnull wrap(id<MTL4CommandBuffer> _Nonnull cb);
void finish(M4Cmd* _Nonnull cmd);
void completed(M4Cmd* _Nonnull cmd);
// Pipelines through the MTL4Compiler. Functions from m4::function carry their library, name and
// constants for it.
id<MTLFunction> _Nullable function(id<MTLLibrary> _Nonnull lib, NSString* _Nonnull name, MTLFunctionConstantValues* _Nullable constants,
                                   NSError* _Nullable* _Nullable err);
id<MTLRenderPipelineState> _Nullable renderPipeline(MTLRenderPipelineDescriptor* _Nonnull d, NSError* _Nullable* _Nullable err);
id<MTLComputePipelineState> _Nullable computePipeline(id<MTLFunction> _Nonnull f, NSError* _Nullable* _Nullable err);
// Functions made with plain newFunctionWithName: come from this library.
void setDefaultLibrary(id<MTLLibrary> _Nonnull lib);
// Samplers bound through argument tables (by resource id).
id<MTLSamplerState> _Nullable sampler(MTLSamplerDescriptor* _Nonnull d);
} // namespace m189::m4
#endif
