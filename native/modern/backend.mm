// metal189 modern: a Metal 4 implementation of Minecraft 26.3's renderpearl backend.
//
// A thin C ABI called from Java through the FFM API (metal189.backend.Mtl). Objects handed to
// Java are +1 retained pointers (CFBridgingRetain) released with mb_release; hot-path calls
// borrow them. Java's threads never drain an autorelease pool, so every call that may
// autorelease runs inside one, and a frame keeps a pool open while it is recorded.
//
// Metal 4 specifics:
// * One MTL4CommandQueue; a frame is one MTL4CommandBuffer recorded with the command
//   allocator of its in-flight slot. Completion is an MTLSharedEvent signalled with the
//   frame's index after each commit.
// * Resources are untracked: every buffer and texture lives in one residency set attached to
//   the queue, and each encoder starts with a queue barrier against all earlier work (the
//   game's passes depend on each other in order; within a pass Minecraft never reads what it
//   writes). Copies inside one compute encoder are separated by encoder barriers.
// * Bindings go through argument tables (buffer addresses, texture and sampler resource ids),
//   one table per frame bound to both render stages. Uniform i -> buffer/texture/sampler i,
//   push constants -> buffer 15, vertex buffer slot s -> buffer 16 + s (the shader translator
//   in MtlShaders.java uses the same layout). Small data (push constants, setBytes-style
//   values) comes from a per-frame upload ring.
// * Pipelines are compiled with an MTL4Compiler; they do not depend on the depth format.
#import <Metal/Metal.h>
#import <QuartzCore/QuartzCore.h>
#import <Foundation/Foundation.h>
#include <pthread.h>
#include <string.h>
#include <vector>
#include <algorithm>

#define EXPORT extern "C" __attribute__((visibility("default")))
#define BORROW(type, p) ((__bridge type)(p))

static constexpr int kSlots = 3;               // frames the CPU may record ahead of the GPU
static constexpr NSUInteger kPushIndex = 15;
static constexpr NSUInteger kVertexBase = 16;
static constexpr NSUInteger kMaxBuffers = 24;
static constexpr NSUInteger kMaxTextures = 16;
static constexpr NSUInteger kUploadBlock = 4u << 20;

extern "C" void* objc_autoreleasePoolPush(void);
extern "C" void objc_autoreleasePoolPop(void* token);

// ---------------------------------------------------------------------------------------------
// Enum tables. Ids are metal189's own (MtlFormats.java), so the Java side never hardcodes
// Metal values and a reordered renderpearl enum cannot shift them.

static MTLPixelFormat pixelFormat(int f) {
    switch (f) {
        case 0: return MTLPixelFormatR8Unorm;          case 1: return MTLPixelFormatR8Snorm;
        case 2: return MTLPixelFormatRG8Unorm;         case 3: return MTLPixelFormatRG8Snorm;
        case 6: return MTLPixelFormatRGBA8Unorm;       case 7: return MTLPixelFormatRGBA8Snorm;
        case 8: return MTLPixelFormatR16Unorm;         case 9: return MTLPixelFormatR16Snorm;
        case 10: return MTLPixelFormatRG16Unorm;       case 11: return MTLPixelFormatRG16Snorm;
        case 14: return MTLPixelFormatRGBA16Unorm;     case 15: return MTLPixelFormatRGBA16Snorm;
        case 16: return MTLPixelFormatR8Uint;          case 17: return MTLPixelFormatR8Sint;
        case 18: return MTLPixelFormatRG8Uint;         case 19: return MTLPixelFormatRG8Sint;
        case 22: return MTLPixelFormatRGBA8Uint;       case 23: return MTLPixelFormatRGBA8Sint;
        case 24: return MTLPixelFormatR16Uint;         case 25: return MTLPixelFormatR16Sint;
        case 26: return MTLPixelFormatRG16Uint;        case 27: return MTLPixelFormatRG16Sint;
        case 30: return MTLPixelFormatRGBA16Uint;      case 31: return MTLPixelFormatRGBA16Sint;
        case 32: return MTLPixelFormatR32Uint;         case 33: return MTLPixelFormatR32Sint;
        case 34: return MTLPixelFormatRG32Uint;        case 35: return MTLPixelFormatRG32Sint;
        case 38: return MTLPixelFormatRGBA32Uint;      case 39: return MTLPixelFormatRGBA32Sint;
        case 40: return MTLPixelFormatR16Float;        case 41: return MTLPixelFormatRG16Float;
        case 43: return MTLPixelFormatRGBA16Float;     case 44: return MTLPixelFormatR32Float;
        case 45: return MTLPixelFormatRG32Float;       case 47: return MTLPixelFormatRGBA32Float;
        case 48: return MTLPixelFormatRGB10A2Unorm;    case 49: return MTLPixelFormatRGB10A2Uint;
        case 50: return MTLPixelFormatRG11B10Float;    case 51: return MTLPixelFormatDepth32Float;
        case 52: return MTLPixelFormatDepth32Float_Stencil8;
        case 53: return MTLPixelFormatDepth32Float_Stencil8;   // no D24S8 on Apple GPUs
        case 54: return MTLPixelFormatDepth16Unorm;    case 55: return MTLPixelFormatStencil8;
        default: return MTLPixelFormatInvalid;         // 3-component formats: no texture equivalent
    }
}

static MTLVertexFormat vertexFormat(int f) {
    static const MTLVertexFormat table[] = {
        MTLVertexFormatUCharNormalized, MTLVertexFormatCharNormalized, MTLVertexFormatUChar2Normalized,
        MTLVertexFormatChar2Normalized, MTLVertexFormatUChar3Normalized, MTLVertexFormatChar3Normalized,
        MTLVertexFormatUChar4Normalized, MTLVertexFormatChar4Normalized, MTLVertexFormatUShortNormalized,
        MTLVertexFormatShortNormalized, MTLVertexFormatUShort2Normalized, MTLVertexFormatShort2Normalized,
        MTLVertexFormatUShort3Normalized, MTLVertexFormatShort3Normalized, MTLVertexFormatUShort4Normalized,
        MTLVertexFormatShort4Normalized, MTLVertexFormatUChar, MTLVertexFormatChar, MTLVertexFormatUChar2,
        MTLVertexFormatChar2, MTLVertexFormatUChar3, MTLVertexFormatChar3, MTLVertexFormatUChar4,
        MTLVertexFormatChar4, MTLVertexFormatUShort, MTLVertexFormatShort, MTLVertexFormatUShort2,
        MTLVertexFormatShort2, MTLVertexFormatUShort3, MTLVertexFormatShort3, MTLVertexFormatUShort4,
        MTLVertexFormatShort4, MTLVertexFormatUInt, MTLVertexFormatInt, MTLVertexFormatUInt2,
        MTLVertexFormatInt2, MTLVertexFormatUInt3, MTLVertexFormatInt3, MTLVertexFormatUInt4,
        MTLVertexFormatInt4, MTLVertexFormatHalf, MTLVertexFormatHalf2, MTLVertexFormatHalf3,
        MTLVertexFormatHalf4, MTLVertexFormatFloat, MTLVertexFormatFloat2, MTLVertexFormatFloat3,
        MTLVertexFormatFloat4, MTLVertexFormatUInt1010102Normalized, MTLVertexFormatInvalid,
        MTLVertexFormatFloatRG11B10,
    };
    return f >= 0 && f < (int)(sizeof table / sizeof table[0]) ? table[f] : MTLVertexFormatInvalid;
}

// renderpearl BlendFactor order: CONSTANT_ALPHA, CONSTANT_COLOR, DST_ALPHA, DST_COLOR, ONE, ONE_MINUS_CONSTANT_ALPHA,
// ONE_MINUS_CONSTANT_COLOR, ONE_MINUS_DST_ALPHA, ONE_MINUS_DST_COLOR, ONE_MINUS_SRC_ALPHA, ONE_MINUS_SRC_COLOR,
// SRC_ALPHA, SRC_ALPHA_SATURATE, SRC_COLOR, ZERO (Java passes its own id, the same order)
static MTLBlendFactor blendFactor(int f) {
    static const MTLBlendFactor table[] = {
        MTLBlendFactorBlendAlpha, MTLBlendFactorBlendColor, MTLBlendFactorDestinationAlpha, MTLBlendFactorDestinationColor,
        MTLBlendFactorOne, MTLBlendFactorOneMinusBlendAlpha, MTLBlendFactorOneMinusBlendColor,
        MTLBlendFactorOneMinusDestinationAlpha, MTLBlendFactorOneMinusDestinationColor, MTLBlendFactorOneMinusSourceAlpha,
        MTLBlendFactorOneMinusSourceColor, MTLBlendFactorSourceAlpha, MTLBlendFactorSourceAlphaSaturated,
        MTLBlendFactorSourceColor, MTLBlendFactorZero,
    };
    return f >= 0 && f < 15 ? table[f] : MTLBlendFactorZero;
}

static MTLBlendOperation blendOp(int op) {
    switch (op) {
        case 1: return MTLBlendOperationSubtract;
        case 2: return MTLBlendOperationReverseSubtract;
        case 3: return MTLBlendOperationMin;
        case 4: return MTLBlendOperationMax;
        default: return MTLBlendOperationAdd;
    }
}

// ALWAYS_PASS, LESS_THAN, LESS_THAN_OR_EQUAL, EQUAL, NOT_EQUAL, GREATER_THAN_OR_EQUAL, GREATER_THAN, NEVER_PASS
static MTLCompareFunction compareFunction(int c) {
    static const MTLCompareFunction table[] = {
        MTLCompareFunctionAlways, MTLCompareFunctionLess, MTLCompareFunctionLessEqual, MTLCompareFunctionEqual,
        MTLCompareFunctionNotEqual, MTLCompareFunctionGreaterEqual, MTLCompareFunctionGreater, MTLCompareFunctionNever,
    };
    return c >= 0 && c < 8 ? table[c] : MTLCompareFunctionAlways;
}

// metal189 primitive ids: 0 points, 1 lines, 2 line strip, 3 triangles, 4 triangle strip
static MTLPrimitiveType primitiveType(int p) {
    switch (p) {
        case 0: return MTLPrimitiveTypePoint;
        case 1: return MTLPrimitiveTypeLine;
        case 2: return MTLPrimitiveTypeLineStrip;
        case 4: return MTLPrimitiveTypeTriangleStrip;
        default: return MTLPrimitiveTypeTriangle;
    }
}

static MTLPrimitiveTopologyClass topologyClass(int p) {
    switch (p) {
        case 0: return MTLPrimitiveTopologyClassPoint;
        case 1: case 2: return MTLPrimitiveTopologyClassLine;
        default: return MTLPrimitiveTopologyClassTriangle;
    }
}

static bool isDepthFormat(MTLPixelFormat f) {
    return f == MTLPixelFormatDepth32Float || f == MTLPixelFormatDepth16Unorm || f == MTLPixelFormatDepth32Float_Stencil8;
}

static void writeError(NSError* error, NSString* fallback, char* buf, int len) {
    if (!buf || len <= 0) return;
    NSString* msg = error ? error.localizedDescription : fallback;
    strlcpy(buf, msg ? msg.UTF8String : "unknown error", (size_t)len);
}

// ---------------------------------------------------------------------------------------------
// Device

static NSString* const kUtilitySource = @R"MSL(
#include <metal_stdlib>
using namespace metal;
struct VOut { float4 pos [[position]]; float2 uv; };
vertex VOut mb_fullscreen(uint vid [[vertex_id]]) {
    float2 p = float2((vid << 1) & 2, vid & 2);
    VOut o;
    o.pos = float4(p * 2.0 - 1.0, 0.0, 1.0);
    o.uv = p;   // the source keeps GL row order: v = 0 is its bottom row, the drawable's last
    return o;
}
fragment float4 mb_present(VOut in [[stage_in]], texture2d<float> src [[texture(0)]]) {
    constexpr sampler s(filter::nearest, address::clamp_to_edge);
    return float4(src.sample(s, in.uv).rgb, 1.0);
}
struct ClearOut { float4 color [[color(0)]]; float depth [[depth(any)]]; };
fragment ClearOut mb_clear(VOut in [[stage_in]], constant float4* v [[buffer(0)]]) {
    ClearOut o;
    o.color = v[0];
    o.depth = v[1].x;
    return o;
}
)MSL";

struct UploadBlock { id<MTLBuffer> buffer; };

struct Device;

struct Slot {
    id<MTL4CommandAllocator> allocator = nil;
    uint64_t lastIndex = 0;                 // the frame index last recorded with it
    std::vector<id<MTLBuffer>> uploads;     // upload blocks this slot's frame used
};

struct Device {
    id<MTLDevice> device = nil;
    id<MTL4CommandQueue> queue = nil;
    id<MTL4Compiler> compiler = nil;
    id<MTLSharedEvent> event = nil;
    id<MTLResidencySet> residency = nil;
    bool residencyDirty = false;
    pthread_mutex_t residencyLock = PTHREAD_MUTEX_INITIALIZER;
    Slot slots[kSlots];
    std::vector<id<MTLBuffer>> freeUploads;
    id<MTLLibrary> utility = nil;
    NSMutableDictionary<NSNumber*, id<MTLRenderPipelineState>>* utilityPipelines = nil;
    id<MTLDepthStencilState> depthAlways = nil, depthOff = nil;
    id<MTLSamplerState> presentSampler = nil;
};

static void residencyAdd(Device* d, id<MTLAllocation> a) {
    if (!a) return;
    pthread_mutex_lock(&d->residencyLock);
    [d->residency addAllocation:a];
    d->residencyDirty = true;
    pthread_mutex_unlock(&d->residencyLock);
}

static void residencyRemove(Device* d, id<MTLAllocation> a) {
    if (!a) return;
    pthread_mutex_lock(&d->residencyLock);
    [d->residency removeAllocation:a];
    d->residencyDirty = true;
    pthread_mutex_unlock(&d->residencyLock);
}

static void residencyCommit(Device* d) {
    pthread_mutex_lock(&d->residencyLock);
    if (d->residencyDirty) {
        [d->residency commit];
        d->residencyDirty = false;
    }
    pthread_mutex_unlock(&d->residencyLock);
}

static Device* g_device = nullptr;   // the engine (rendering inside the game's frames) shares it

EXPORT void* mb_device_handle_mtl(void* dev) { return (__bridge void*)((Device*)dev)->device; }
EXPORT void* mb_device_queue(void* dev) { return (__bridge void*)((Device*)dev)->queue; }
EXPORT void* mb_device_compiler(void* dev) { return (__bridge void*)((Device*)dev)->compiler; }

static id<MTLRenderPipelineState> compilePipeline(Device* d, MTL4RenderPipelineDescriptor* pd, NSError** err) {
    return [d->compiler newRenderPipelineStateWithDescriptor:pd compilerTaskOptions:nil error:err];
}

static MTL4LibraryFunctionDescriptor* functionIn(id<MTLLibrary> lib, NSString* name) {
    MTL4LibraryFunctionDescriptor* f = [MTL4LibraryFunctionDescriptor new];
    f.library = lib;
    f.name = name;
    return f;
}

EXPORT void* mb_device_create(char* err, int errLen) {
    @autoreleasepool {
        id<MTLDevice> dev = MTLCreateSystemDefaultDevice();
        if (!dev) { writeError(nil, @"no Metal device", err, errLen); return nullptr; }
        if (@available(macOS 26.0, *)) {
        } else {
            writeError(nil, @"Metal 4 needs macOS 26", err, errLen);
            return nullptr;
        }
        if (![dev supportsFamily:MTLGPUFamilyMetal4]) {
            writeError(nil, @"this GPU does not support Metal 4", err, errLen);
            return nullptr;
        }
        Device* d = new Device();
        d->device = dev;
        NSError* e = nil;
        MTL4CommandQueueDescriptor* qd = [MTL4CommandQueueDescriptor new];
        qd.label = @"metal189";
        d->queue = [dev newMTL4CommandQueueWithDescriptor:qd error:&e];
        MTL4CompilerDescriptor* cd = [MTL4CompilerDescriptor new];
        cd.label = @"metal189";
        d->compiler = [dev newCompilerWithDescriptor:cd error:&e];
        MTLResidencySetDescriptor* rd = [MTLResidencySetDescriptor new];
        rd.label = @"metal189 resources";
        rd.initialCapacity = 4096;
        d->residency = [dev newResidencySetWithDescriptor:rd error:&e];
        d->event = [dev newSharedEvent];
        if (!d->queue || !d->compiler || !d->residency || !d->event) {
            writeError(e, @"cannot create the Metal 4 queue", err, errLen);
            delete d;
            return nullptr;
        }
        d->event.signaledValue = 0;
        [d->queue addResidencySet:d->residency];
        [d->residency requestResidency];
        for (int i = 0; i < kSlots; i++) d->slots[i].allocator = [dev newCommandAllocator];

        MTL4LibraryDescriptor* ld = [MTL4LibraryDescriptor new];
        ld.source = kUtilitySource;
        ld.name = @"metal189 utility";
        d->utility = [d->compiler newLibraryWithDescriptor:ld error:&e];
        if (!d->utility) {
            writeError(e, @"cannot compile the utility shaders", err, errLen);
            delete d;
            return nullptr;
        }
        d->utilityPipelines = [NSMutableDictionary new];
        MTLDepthStencilDescriptor* ds = [MTLDepthStencilDescriptor new];
        ds.depthCompareFunction = MTLCompareFunctionAlways;
        ds.depthWriteEnabled = YES;
        d->depthAlways = [dev newDepthStencilStateWithDescriptor:ds];
        ds.depthWriteEnabled = NO;
        d->depthOff = [dev newDepthStencilStateWithDescriptor:ds];
        g_device = d;
        return d;
    }
}

EXPORT void mb_device_destroy(void* dev) {
    Device* d = (Device*)dev;
    if (g_device == d) g_device = nullptr;
    @autoreleasepool {
        [d->residency endResidency];
        delete d;
    }
}

EXPORT void mb_device_name(void* dev, char* buf, int len) {
    @autoreleasepool { strlcpy(buf, ((Device*)dev)->device.name.UTF8String, (size_t)len); }
}

// out: maxBufferLength, recommendedMaxWorkingSetSize, hardware ray tracing (Apple 9+), max texture size
EXPORT void mb_device_limits(void* dev, int64_t* out) {
    id<MTLDevice> d = ((Device*)dev)->device;
    out[0] = (int64_t)d.maxBufferLength;
    out[1] = (int64_t)d.recommendedMaxWorkingSetSize;
    out[2] = d.supportsRaytracing && [d supportsFamily:MTLGPUFamilyApple9] ? 1 : 0;
    out[3] = 16384;
}

EXPORT uint64_t mb_completed(void* dev) { return ((Device*)dev)->event.signaledValue; }

// Waits until frame `index` has finished on the GPU (timeoutNs < 0: forever). 1 when it has.
EXPORT int mb_wait(void* dev, uint64_t index, int64_t timeoutNs) {
    Device* d = (Device*)dev;
    if (d->event.signaledValue >= index) return 1;
    uint64_t ms = timeoutNs < 0 ? UINT64_MAX : (uint64_t)((timeoutNs + 999999) / 1000000);
    return [d->event waitUntilSignaledValue:index timeoutMS:ms] ? 1 : 0;
}

// ---------------------------------------------------------------------------------------------
// Resources

EXPORT void mb_release(void* obj) {
    if (!obj) return;
    @autoreleasepool { CFRelease(obj); }
}

// Releases a buffer or texture the GPU has finished with, and drops it from the residency set.
EXPORT void mb_release_resource(void* dev, void* obj) {
    if (!obj) return;
    @autoreleasepool {
        id o = BORROW(id, obj);
        if ([o conformsToProtocol:@protocol(MTLAllocation)]) {
            if (![o conformsToProtocol:@protocol(MTLTexture)] || ((id<MTLTexture>)o).parentTexture == nil)
                residencyRemove((Device*)dev, (id<MTLAllocation>)o);
        }
        CFRelease(obj);
    }
}

EXPORT void* mb_buffer_create(void* dev, int64_t size) {
    @autoreleasepool {
        Device* d = (Device*)dev;
        // std140 blocks are padded to 16 bytes in MSL, and bindings are validated against that
        NSUInteger length = ((NSUInteger)std::max<int64_t>(size, 16) + 15) & ~(NSUInteger)15;
        id<MTLBuffer> b = [d->device newBufferWithLength:length
                                                options:MTLResourceStorageModeShared | MTLResourceHazardTrackingModeUntracked];
        if (!b) return nullptr;
        residencyAdd(d, b);
        return (void*)CFBridgingRetain(b);
    }
}

EXPORT void* mb_buffer_contents(void* buf) { return BORROW(id<MTLBuffer>, buf).contents; }
EXPORT uint64_t mb_buffer_address(void* buf) { return BORROW(id<MTLBuffer>, buf).gpuAddress; }

EXPORT void mb_set_label(void* obj, const char* label) {
    @autoreleasepool {
        id o = BORROW(id, obj);
        if ([o respondsToSelector:@selector(setLabel:)]) [o setLabel:[NSString stringWithUTF8String:label]];
    }
}

// usage: GpuTexture bits (1 copy dst, 2 copy src, 4 sampled, 8 render attachment, 16 cubemap)
EXPORT void* mb_texture_create(void* dev, int format, int width, int height, int layers, int mips, int usage) {
    @autoreleasepool {
        Device* d = (Device*)dev;
        MTLPixelFormat pf = pixelFormat(format);
        if (pf == MTLPixelFormatInvalid) return nullptr;
        MTLTextureDescriptor* td = [MTLTextureDescriptor new];
        bool cube = (usage & 16) != 0;
        td.textureType = cube ? MTLTextureTypeCube : (layers > 1 ? MTLTextureType2DArray : MTLTextureType2D);
        td.pixelFormat = pf;
        td.width = (NSUInteger)width;
        td.height = (NSUInteger)height;
        td.arrayLength = cube ? 1 : (NSUInteger)std::max(layers, 1);
        td.mipmapLevelCount = (NSUInteger)std::max(mips, 1);
        td.storageMode = MTLStorageModePrivate;
        td.hazardTrackingMode = MTLHazardTrackingModeUntracked;
        MTLTextureUsage u = MTLTextureUsageShaderRead;
        if (usage & 8) u |= MTLTextureUsageRenderTarget;
        td.usage = u;
        id<MTLTexture> t = [d->device newTextureWithDescriptor:td];
        if (!t) return nullptr;
        residencyAdd(d, t);
        return (void*)CFBridgingRetain(t);
    }
}

EXPORT void* mb_texture_view(void* tex, int baseMip, int mipCount) {
    @autoreleasepool {
        id<MTLTexture> t = BORROW(id<MTLTexture>, tex);
        NSUInteger slices = t.textureType == MTLTextureTypeCube ? 6 : t.arrayLength;
        id<MTLTexture> v = [t newTextureViewWithPixelFormat:t.pixelFormat textureType:t.textureType
                                                     levels:NSMakeRange((NSUInteger)baseMip, (NSUInteger)mipCount)
                                                     slices:NSMakeRange(0, slices)];
        return v ? (void*)CFBridgingRetain(v) : nullptr;
    }
}

static NSUInteger bytesPerPixel(MTLPixelFormat pf) {
    switch (pf) {
        case MTLPixelFormatR8Unorm: case MTLPixelFormatR8Snorm: case MTLPixelFormatR8Uint: case MTLPixelFormatR8Sint: return 1;
        case MTLPixelFormatRG8Unorm: case MTLPixelFormatRG8Snorm: case MTLPixelFormatRG8Uint: case MTLPixelFormatRG8Sint:
        case MTLPixelFormatR16Unorm: case MTLPixelFormatR16Snorm: case MTLPixelFormatR16Uint: case MTLPixelFormatR16Sint:
        case MTLPixelFormatR16Float: return 2;
        case MTLPixelFormatRGBA16Unorm: case MTLPixelFormatRGBA16Snorm: case MTLPixelFormatRGBA16Uint:
        case MTLPixelFormatRGBA16Sint: case MTLPixelFormatRGBA16Float: case MTLPixelFormatRG32Float:
        case MTLPixelFormatRG32Uint: case MTLPixelFormatRG32Sint: return 8;
        case MTLPixelFormatRGBA32Float: case MTLPixelFormatRGBA32Uint: case MTLPixelFormatRGBA32Sint: return 16;
        default: return 4;
    }
}

// A texture-buffer view of `length` bytes of a buffer (texel buffer uniforms); offset must be aligned.
EXPORT void* mb_texel_view(void* buf, int64_t offset, int64_t length, int format) {
    @autoreleasepool {
        id<MTLBuffer> b = BORROW(id<MTLBuffer>, buf);
        MTLPixelFormat pf = pixelFormat(format);
        NSUInteger bpp = bytesPerPixel(pf);
        NSUInteger width = (NSUInteger)length / bpp;
        if (width == 0) width = 1;
        MTLTextureDescriptor* td = [MTLTextureDescriptor textureBufferDescriptorWithPixelFormat:pf width:width
                                                                              resourceOptions:b.resourceOptions
                                                                                        usage:MTLTextureUsageShaderRead];
        id<MTLTexture> t = [b newTextureWithDescriptor:td offset:(NSUInteger)offset bytesPerRow:width * bpp];
        return t ? (void*)CFBridgingRetain(t) : nullptr;
    }
}

EXPORT int64_t mb_texel_alignment(void* dev, int format) {
    return (int64_t)[((Device*)dev)->device minimumLinearTextureAlignmentForPixelFormat:pixelFormat(format)];
}

// address: 0 repeat, 1 clamp to edge. filter: 0 nearest, 1 linear. mip: 0 none, 1 nearest, 2 linear.
// compare: -1 none, else a compare function id (shadow samplers of the engine).
EXPORT void* mb_sampler_create(void* dev, int addrU, int addrV, int minF, int magF, int mipF, float maxLod, int aniso) {
    @autoreleasepool {
        MTLSamplerDescriptor* sd = [MTLSamplerDescriptor new];
        sd.sAddressMode = addrU == 0 ? MTLSamplerAddressModeRepeat : MTLSamplerAddressModeClampToEdge;
        sd.tAddressMode = addrV == 0 ? MTLSamplerAddressModeRepeat : MTLSamplerAddressModeClampToEdge;
        sd.rAddressMode = MTLSamplerAddressModeClampToEdge;
        sd.minFilter = minF == 0 ? MTLSamplerMinMagFilterNearest : MTLSamplerMinMagFilterLinear;
        sd.magFilter = magF == 0 ? MTLSamplerMinMagFilterNearest : MTLSamplerMinMagFilterLinear;
        sd.mipFilter = mipF == 0 ? MTLSamplerMipFilterNotMipmapped : (mipF == 1 ? MTLSamplerMipFilterNearest : MTLSamplerMipFilterLinear);
        sd.lodMaxClamp = maxLod;
        sd.maxAnisotropy = (NSUInteger)std::clamp(aniso, 1, 16);
        sd.supportArgumentBuffers = YES;   // bound through argument tables by resource id
        id<MTLSamplerState> s = [((Device*)dev)->device newSamplerStateWithDescriptor:sd];
        return s ? (void*)CFBridgingRetain(s) : nullptr;
    }
}

// ---------------------------------------------------------------------------------------------
// Shaders and pipelines

EXPORT void* mb_library(void* dev, const char* source, const char* name, char* err, int errLen) {
    @autoreleasepool {
        Device* d = (Device*)dev;
        MTLCompileOptions* opts = [MTLCompileOptions new];
        opts.languageVersion = MTLLanguageVersion4_0;
        opts.mathMode = MTLMathModeFast;
        MTL4LibraryDescriptor* ld = [MTL4LibraryDescriptor new];
        ld.source = [NSString stringWithUTF8String:source];
        ld.options = opts;
        ld.name = [NSString stringWithUTF8String:name];
        NSError* e = nil;
        id<MTLLibrary> lib = [d->compiler newLibraryWithDescriptor:ld error:&e];
        if (!lib) { writeError(e, @"Metal shader compile failed", err, errLen); return nullptr; }
        return (void*)CFBridgingRetain(lib);
    }
}

// desc (ints):
//   nVertexBuffers, per buffer: slot, stride, stepRate (0 = per vertex)
//   nAttributes,    per attribute: location, bufferSlot, offset, vertex format id
//   nColor,         per target: format id (-1 unused), writeMask, blend, srcRGB, dstRGB, opRGB, srcA, dstA, opA
//   primitive id
EXPORT void* mb_pipeline(void* dev, void* vlib, const char* ventry, void* flib, const char* fentry, const int* desc,
                         const char* label, char* err, int errLen) {
    @autoreleasepool {
        Device* d = (Device*)dev;
        MTL4RenderPipelineDescriptor* pd = [MTL4RenderPipelineDescriptor new];
        pd.label = [NSString stringWithUTF8String:label];
        pd.vertexFunctionDescriptor = functionIn(BORROW(id<MTLLibrary>, vlib), [NSString stringWithUTF8String:ventry]);
        if (flib) pd.fragmentFunctionDescriptor = functionIn(BORROW(id<MTLLibrary>, flib), [NSString stringWithUTF8String:fentry]);
        else pd.rasterizationEnabled = NO;
        int i = 0;
        MTLVertexDescriptor* vd = [MTLVertexDescriptor vertexDescriptor];
        int nBuffers = desc[i++];
        for (int b = 0; b < nBuffers; b++) {
            int slot = desc[i++], stride = desc[i++], step = desc[i++];
            MTLVertexBufferLayoutDescriptor* l = vd.layouts[kVertexBase + slot];
            l.stride = (NSUInteger)std::max(stride, 4);
            if (step > 0) {
                l.stepFunction = MTLVertexStepFunctionPerInstance;
                l.stepRate = (NSUInteger)step;
            } else {
                l.stepFunction = MTLVertexStepFunctionPerVertex;
            }
        }
        int nAttribs = desc[i++];
        for (int a = 0; a < nAttribs; a++) {
            int location = desc[i++], slot = desc[i++], offset = desc[i++], fmt = desc[i++];
            MTLVertexAttributeDescriptor* ad = vd.attributes[location];
            ad.format = vertexFormat(fmt);
            ad.offset = (NSUInteger)offset;
            ad.bufferIndex = (NSUInteger)(kVertexBase + slot);
        }
        if (nBuffers > 0) pd.vertexDescriptor = vd;
        int nColor = desc[i++];
        for (int c = 0; c < nColor; c++) {
            int fmt = desc[i++], mask = desc[i++], blend = desc[i++];
            int sRGB = desc[i++], dRGB = desc[i++], oRGB = desc[i++], sA = desc[i++], dA = desc[i++], oA = desc[i++];
            if (fmt < 0) continue;
            MTL4RenderPipelineColorAttachmentDescriptor* ca = pd.colorAttachments[c];
            ca.pixelFormat = pixelFormat(fmt);
            MTLColorWriteMask wm = MTLColorWriteMaskNone;
            if (mask & 1) wm |= MTLColorWriteMaskRed;
            if (mask & 2) wm |= MTLColorWriteMaskGreen;
            if (mask & 4) wm |= MTLColorWriteMaskBlue;
            if (mask & 8) wm |= MTLColorWriteMaskAlpha;
            ca.writeMask = wm;
            ca.blendingState = blend ? MTL4BlendStateEnabled : MTL4BlendStateDisabled;
            if (blend) {
                ca.sourceRGBBlendFactor = blendFactor(sRGB);
                ca.destinationRGBBlendFactor = blendFactor(dRGB);
                ca.rgbBlendOperation = blendOp(oRGB);
                ca.sourceAlphaBlendFactor = blendFactor(sA);
                ca.destinationAlphaBlendFactor = blendFactor(dA);
                ca.alphaBlendOperation = blendOp(oA);
            }
        }
        pd.inputPrimitiveTopology = topologyClass(desc[i++]);
        NSError* e = nil;
        id<MTLRenderPipelineState> pso = compilePipeline(d, pd, &e);
        if (!pso) { writeError(e, @"pipeline creation failed", err, errLen); return nullptr; }
        return (void*)CFBridgingRetain(pso);
    }
}

EXPORT void* mb_depth_state(void* dev, int compare, int write) {
    @autoreleasepool {
        MTLDepthStencilDescriptor* ds = [MTLDepthStencilDescriptor new];
        ds.depthCompareFunction = compareFunction(compare);
        ds.depthWriteEnabled = write != 0;
        return (void*)CFBridgingRetain([((Device*)dev)->device newDepthStencilStateWithDescriptor:ds]);
    }
}

// kind 0: present (into `color`), 1: clear (color + depth formats of the target)
static id<MTLRenderPipelineState> utilityPipeline(Device* d, int kind, MTLPixelFormat color) {
    NSNumber* key = @(((uint64_t)kind << 32) | (uint64_t)color);
    id<MTLRenderPipelineState> pso = d->utilityPipelines[key];
    if (pso) return pso;
    MTL4RenderPipelineDescriptor* pd = [MTL4RenderPipelineDescriptor new];
    pd.vertexFunctionDescriptor = functionIn(d->utility, @"mb_fullscreen");
    pd.fragmentFunctionDescriptor = functionIn(d->utility, kind == 0 ? @"mb_present" : @"mb_clear");
    if (color != MTLPixelFormatInvalid) pd.colorAttachments[0].pixelFormat = color;
    NSError* e = nil;
    pso = compilePipeline(d, pd, &e);
    if (!pso) {
        NSLog(@"metal189: utility pipeline: %@", e);
        return nil;
    }
    d->utilityPipelines[key] = pso;
    return pso;
}

// ---------------------------------------------------------------------------------------------
// Frames

struct Frame {
    Device* d;
    id<MTL4CommandBuffer> cb;
    id<MTL4ComputeCommandEncoder> copies;   // open copy encoder, nil when none
    id<MTL4ArgumentTable> table;
    Slot* slot;
    uint64_t index;
    void* pool;
    // upload ring for small per-draw data
    id<MTLBuffer> upload;
    size_t uploadOffset;
    std::vector<id<CAMetalDrawable>> drawables;   // presented by this frame
};

static id<MTL4ArgumentTable> newTable(Device* d) {
    MTL4ArgumentTableDescriptor* td = [MTL4ArgumentTableDescriptor new];
    td.maxBufferBindCount = kMaxBuffers;
    td.maxTextureBindCount = kMaxTextures;
    td.maxSamplerStateBindCount = kMaxTextures;
    td.initializeBindings = YES;
    NSError* e = nil;
    return [d->device newArgumentTableWithDescriptor:td error:&e];
}

// Starts recording frame `index` into the command allocator of its slot. The caller has made sure
// the frame that last used that slot is done (mb_wait on index - kSlots).
EXPORT void* mb_frame_begin(void* dev, uint64_t index) {
    Device* d = (Device*)dev;
    Frame* f = new Frame();
    f->pool = objc_autoreleasePoolPush();
    f->d = d;
    f->index = index;
    f->slot = &d->slots[index % kSlots];
    if (f->slot->lastIndex) [d->event waitUntilSignaledValue:f->slot->lastIndex timeoutMS:UINT64_MAX];
    [f->slot->allocator reset];
    for (id<MTLBuffer> b : f->slot->uploads) d->freeUploads.push_back(b);
    f->slot->uploads.clear();
    f->slot->lastIndex = index;
    f->cb = [d->device newCommandBuffer];
    [f->cb beginCommandBufferWithAllocator:f->slot->allocator];
    f->cb.label = [NSString stringWithFormat:@"frame %llu", index];
    f->table = newTable(d);
    return f;
}

// Bump-allocates `size` bytes (aligned to 256) of upload memory for this frame.
static id<MTLBuffer> uploadAlloc(Frame* f, size_t size, size_t* offset) {
    size_t aligned = (size + 255) & ~(size_t)255;
    if (!f->upload || f->uploadOffset + aligned > f->upload.length) {
        size_t want = std::max(aligned, (size_t)kUploadBlock);
        id<MTLBuffer> b = nil;
        if (want == kUploadBlock && !f->d->freeUploads.empty()) {
            b = f->d->freeUploads.back();
            f->d->freeUploads.pop_back();
        } else {
            b = [f->d->device newBufferWithLength:want options:MTLResourceStorageModeShared | MTLResourceHazardTrackingModeUntracked];
            b.label = @"metal189 upload";
            residencyAdd(f->d, b);
        }
        f->slot->uploads.push_back(b);
        f->upload = b;
        f->uploadOffset = 0;
    }
    *offset = f->uploadOffset;
    f->uploadOffset += aligned;
    return f->upload;
}

static void endCopies(Frame* f) {
    if (f->copies) {
        [f->copies endEncoding];
        f->copies = nil;
    }
}

static id<MTL4ComputeCommandEncoder> copies(Frame* f) {
    if (!f->copies) {
        f->copies = [f->cb computeCommandEncoder];
        [f->copies barrierAfterQueueStages:MTLStageAll
                              beforeStages:MTLStageBlit | MTLStageDispatch | MTLStageAccelerationStructure
                         visibilityOptions:MTL4VisibilityOptionDevice];
    } else {
        [f->copies barrierAfterEncoderStages:MTLStageBlit | MTLStageDispatch | MTLStageAccelerationStructure
                         beforeEncoderStages:MTLStageBlit | MTLStageDispatch | MTLStageAccelerationStructure
                           visibilityOptions:MTL4VisibilityOptionDevice];
    }
    return f->copies;
}

EXPORT void* mb_frame_command_buffer(void* frame) {
    Frame* f = (Frame*)frame;
    endCopies(f);
    return (__bridge void*)f->cb;
}

// Commits the frame; the shared event reaches `index` when the GPU finishes it.
EXPORT void mb_frame_commit(void* frame) {
    Frame* f = (Frame*)frame;
    Device* d = f->d;
    @autoreleasepool {
        endCopies(f);
        [f->cb endCommandBuffer];
        residencyCommit(d);
        for (id<CAMetalDrawable> dr : f->drawables) [d->queue waitForDrawable:dr];
        id<MTL4CommandBuffer> cbs[1] = {f->cb};
        [d->queue commit:cbs count:1];
        for (id<CAMetalDrawable> dr : f->drawables) [d->queue signalDrawable:dr];
        [d->queue signalEvent:d->event value:f->index];
        for (id<CAMetalDrawable> dr : f->drawables) [dr present];
    }
    f->drawables.clear();
    f->cb = nil;
    f->table = nil;
    f->upload = nil;
    void* pool = f->pool;
    delete f;
    objc_autoreleasePoolPop(pool);
}

// ---------------------------------------------------------------------------------------------
// Copies (one compute encoder per run of copies)

EXPORT void mb_copy_buffer(void* frame, void* src, int64_t srcOff, void* dst, int64_t dstOff, int64_t size) {
    Frame* f = (Frame*)frame;
    [copies(f) copyFromBuffer:BORROW(id<MTLBuffer>, src) sourceOffset:(NSUInteger)srcOff
                     toBuffer:BORROW(id<MTLBuffer>, dst) destinationOffset:(NSUInteger)dstOff size:(NSUInteger)size];
}

// Copies `size` bytes from CPU memory into a buffer through this frame's upload ring.
EXPORT void mb_write_buffer(void* frame, const void* data, int64_t size, void* dst, int64_t dstOff) {
    Frame* f = (Frame*)frame;
    size_t off = 0;
    id<MTLBuffer> up = uploadAlloc(f, (size_t)size, &off);
    memcpy((uint8_t*)up.contents + off, data, (size_t)size);
    [copies(f) copyFromBuffer:up sourceOffset:off toBuffer:BORROW(id<MTLBuffer>, dst) destinationOffset:(NSUInteger)dstOff
                         size:(NSUInteger)size];
}

EXPORT void mb_copy_buffer_to_texture(void* frame, void* src, int64_t srcOff, int64_t bytesPerRow, int64_t bytesPerImage,
                                      void* tex, int slice, int mip, int x, int y, int w, int h) {
    Frame* f = (Frame*)frame;
    [copies(f) copyFromBuffer:BORROW(id<MTLBuffer>, src) sourceOffset:(NSUInteger)srcOff
            sourceBytesPerRow:(NSUInteger)bytesPerRow sourceBytesPerImage:(NSUInteger)bytesPerImage
                   sourceSize:MTLSizeMake((NSUInteger)w, (NSUInteger)h, 1)
                    toTexture:BORROW(id<MTLTexture>, tex) destinationSlice:(NSUInteger)slice
             destinationLevel:(NSUInteger)mip destinationOrigin:MTLOriginMake((NSUInteger)x, (NSUInteger)y, 0)];
}

// Uploads pixels from CPU memory into a texture region through the upload ring.
EXPORT void mb_write_texture(void* frame, const void* data, int64_t bytesPerRow, void* tex, int slice, int mip,
                             int x, int y, int w, int h) {
    Frame* f = (Frame*)frame;
    size_t size = (size_t)bytesPerRow * (size_t)h, off = 0;
    id<MTLBuffer> up = uploadAlloc(f, size, &off);
    memcpy((uint8_t*)up.contents + off, data, size);
    [copies(f) copyFromBuffer:up sourceOffset:off sourceBytesPerRow:(NSUInteger)bytesPerRow sourceBytesPerImage:size
                   sourceSize:MTLSizeMake((NSUInteger)w, (NSUInteger)h, 1)
                    toTexture:BORROW(id<MTLTexture>, tex) destinationSlice:(NSUInteger)slice
             destinationLevel:(NSUInteger)mip destinationOrigin:MTLOriginMake((NSUInteger)x, (NSUInteger)y, 0)];
}

EXPORT void mb_copy_texture_to_buffer(void* frame, void* tex, int mip, int x, int y, int w, int h, void* dst, int64_t dstOff,
                                      int64_t bytesPerRow) {
    Frame* f = (Frame*)frame;
    id<MTLTexture> t = BORROW(id<MTLTexture>, tex);
    MTLBlitOption opt = t.pixelFormat == MTLPixelFormatDepth32Float_Stencil8 ? MTLBlitOptionDepthFromDepthStencil : MTLBlitOptionNone;
    [copies(f) copyFromTexture:t sourceSlice:0 sourceLevel:(NSUInteger)mip sourceOrigin:MTLOriginMake((NSUInteger)x, (NSUInteger)y, 0)
                    sourceSize:MTLSizeMake((NSUInteger)w, (NSUInteger)h, 1) toBuffer:BORROW(id<MTLBuffer>, dst)
             destinationOffset:(NSUInteger)dstOff destinationBytesPerRow:(NSUInteger)bytesPerRow
       destinationBytesPerImage:(NSUInteger)(bytesPerRow * h) options:opt];
}

EXPORT void mb_copy_texture_to_texture(void* frame, void* src, void* dst, int mip, int sx, int sy, int dx, int dy, int w, int h) {
    Frame* f = (Frame*)frame;
    [copies(f) copyFromTexture:BORROW(id<MTLTexture>, src) sourceSlice:0 sourceLevel:(NSUInteger)mip
                  sourceOrigin:MTLOriginMake((NSUInteger)sx, (NSUInteger)sy, 0) sourceSize:MTLSizeMake((NSUInteger)w, (NSUInteger)h, 1)
                     toTexture:BORROW(id<MTLTexture>, dst) destinationSlice:0 destinationLevel:(NSUInteger)mip
             destinationOrigin:MTLOriginMake((NSUInteger)dx, (NSUInteger)dy, 0)];
}

// ---------------------------------------------------------------------------------------------
// Render passes

struct Pass {
    Frame* f;
    id<MTL4RenderCommandEncoder> enc;
    int width, height;
    bool hasDepth;
};

static void setDepthAttachment(MTL4RenderPassDescriptor* rp, id<MTLTexture> depth, int mip, MTLLoadAction load, double clear) {
    rp.depthAttachment.texture = depth;
    rp.depthAttachment.level = (NSUInteger)mip;
    rp.depthAttachment.loadAction = load;
    rp.depthAttachment.storeAction = MTLStoreActionStore;
    rp.depthAttachment.clearDepth = clear;
    if (depth.pixelFormat == MTLPixelFormatDepth32Float_Stencil8) {
        rp.stencilAttachment.texture = depth;
        rp.stencilAttachment.level = (NSUInteger)mip;
        rp.stencilAttachment.loadAction = load;
        rp.stencilAttachment.storeAction = MTLStoreActionStore;
    }
}

static id<MTL4RenderCommandEncoder> beginEncoder(Frame* f, MTL4RenderPassDescriptor* rp, NSString* label) {
    endCopies(f);
    id<MTL4RenderCommandEncoder> enc = [f->cb renderCommandEncoderWithDescriptor:rp];
    if (label) enc.label = label;
    [enc barrierAfterQueueStages:MTLStageAll beforeStages:MTLStageVertex | MTLStageFragment
               visibilityOptions:MTL4VisibilityOptionDevice];
    return enc;
}

// colors: textures (nullptr = unused attachment), mips: their levels; clearMask bit i: clear colour i with clears[4i..]
EXPORT void* mb_pass_begin(void* frame, int nColor, void** colors, const int* mips, int clearMask, const float* clears,
                           void* depth, int depthMip, int clearDepth, double depthValue, int width, int height, const char* label) {
    Frame* f = (Frame*)frame;
    @autoreleasepool {
        MTL4RenderPassDescriptor* rp = [MTL4RenderPassDescriptor new];
        for (int i = 0; i < nColor; i++) {
            if (!colors[i]) continue;
            MTLRenderPassColorAttachmentDescriptor* ca = rp.colorAttachments[i];
            ca.texture = BORROW(id<MTLTexture>, colors[i]);
            ca.level = (NSUInteger)mips[i];
            bool clear = (clearMask >> i) & 1;
            ca.loadAction = clear ? MTLLoadActionClear : MTLLoadActionLoad;
            ca.clearColor = MTLClearColorMake(clears[i * 4], clears[i * 4 + 1], clears[i * 4 + 2], clears[i * 4 + 3]);
            ca.storeAction = MTLStoreActionStore;
        }
        if (depth) setDepthAttachment(rp, BORROW(id<MTLTexture>, depth), depthMip, clearDepth ? MTLLoadActionClear : MTLLoadActionLoad, depthValue);
        rp.renderTargetWidth = (NSUInteger)width;
        rp.renderTargetHeight = (NSUInteger)height;
        Pass* p = new Pass();
        p->f = f;
        p->enc = beginEncoder(f, rp, label ? [NSString stringWithUTF8String:label] : nil);
        p->width = width;
        p->height = height;
        p->hasDepth = depth != nullptr;
        [p->enc setArgumentTable:f->table atStages:MTLRenderStageVertex | MTLRenderStageFragment];
        [p->enc setFrontFacingWinding:MTLWindingClockwise];
        return p;
    }
}

EXPORT void mb_pass_end(void* pass) {
    Pass* p = (Pass*)pass;
    [p->enc endEncoding];
    delete p;
}

EXPORT void mb_pass_push_debug(void* pass, const char* label) {
    @autoreleasepool { [((Pass*)pass)->enc pushDebugGroup:[NSString stringWithUTF8String:label]]; }
}

EXPORT void mb_pass_pop_debug(void* pass) { [((Pass*)pass)->enc popDebugGroup]; }

// cull: 0 none, 1 back. fill: 0 fill, 1 lines.
EXPORT void mb_pass_set_pipeline(void* pass, void* pso, void* depthState, int cull, int fill, float bias, float slope) {
    Pass* p = (Pass*)pass;
    [p->enc setRenderPipelineState:BORROW(id<MTLRenderPipelineState>, pso)];
    [p->enc setDepthStencilState:p->hasDepth ? BORROW(id<MTLDepthStencilState>, depthState) : nil];
    [p->enc setCullMode:cull ? MTLCullModeBack : MTLCullModeNone];
    [p->enc setTriangleFillMode:fill ? MTLTriangleFillModeLines : MTLTriangleFillModeFill];
    [p->enc setDepthBias:bias slopeScale:slope clamp:0.0f];
}

// GL-style scissor (origin at the bottom left): targets keep GL row order, so it maps to the same rows.
EXPORT void mb_pass_scissor(void* pass, int x, int y, int w, int h) {
    Pass* p = (Pass*)pass;
    int x0 = std::clamp(x, 0, p->width), y0 = std::clamp(y, 0, p->height);
    int x1 = std::clamp(x + w, 0, p->width), y1 = std::clamp(y + h, 0, p->height);
    MTLScissorRect r = {(NSUInteger)x0, (NSUInteger)y0, (NSUInteger)std::max(x1 - x0, 0), (NSUInteger)std::max(y1 - y0, 0)};
    if (r.width == 0 || r.height == 0) r = {0, 0, 1, 1};
    [p->enc setScissorRect:r];
}

EXPORT void mb_pass_viewport(void* pass, int x, int y, int w, int h) {
    MTLViewport v = {(double)x, (double)y, (double)w, (double)h, 0.0, 1.0};
    [((Pass*)pass)->enc setViewport:v];
}

// kinds: 0 none, 1 buffer (obj + offset), 2 texture + sampler, 3 texture (texel buffer view)
EXPORT void mb_pass_bind(void* pass, int count, const int* kinds, void** objs, void** samplers, const int64_t* offsets) {
    Pass* p = (Pass*)pass;
    id<MTL4ArgumentTable> t = p->f->table;
    for (int i = 0; i < count; i++) {
        switch (kinds[i]) {
            case 1: [t setAddress:BORROW(id<MTLBuffer>, objs[i]).gpuAddress + (uint64_t)offsets[i] atIndex:(NSUInteger)i]; break;
            case 2:
                [t setTexture:BORROW(id<MTLTexture>, objs[i]).gpuResourceID atIndex:(NSUInteger)i];
                [t setSamplerState:BORROW(id<MTLSamplerState>, samplers[i]).gpuResourceID atIndex:(NSUInteger)i];
                break;
            case 3: [t setTexture:BORROW(id<MTLTexture>, objs[i]).gpuResourceID atIndex:(NSUInteger)i]; break;
            default: break;
        }
    }
}

EXPORT void mb_pass_vertex_buffer(void* pass, int slot, void* buf, int64_t offset) {
    Pass* p = (Pass*)pass;
    [p->f->table setAddress:BORROW(id<MTLBuffer>, buf).gpuAddress + (uint64_t)offset atIndex:kVertexBase + (NSUInteger)slot];
}

EXPORT void mb_pass_push_constants(void* pass, const void* data, int length) {
    Pass* p = (Pass*)pass;
    size_t off = 0;
    id<MTLBuffer> b = uploadAlloc(p->f, (size_t)length, &off);
    memcpy((uint8_t*)b.contents + off, data, (size_t)length);
    [p->f->table setAddress:b.gpuAddress + off atIndex:kPushIndex];
}

EXPORT void mb_pass_draw(void* pass, int prim, int first, int count, int instances, int baseInstance) {
    [((Pass*)pass)->enc drawPrimitives:primitiveType(prim) vertexStart:(NSUInteger)first vertexCount:(NSUInteger)count
                         instanceCount:(NSUInteger)std::max(instances, 1) baseInstance:(NSUInteger)baseInstance];
}

// indexType: 0 16-bit, 1 32-bit
EXPORT void mb_pass_draw_indexed(void* pass, int prim, int indexCount, int indexType, void* ib, int64_t ibOffset,
                                 int instances, int baseVertex, int baseInstance) {
    id<MTLBuffer> b = BORROW(id<MTLBuffer>, ib);
    [((Pass*)pass)->enc drawIndexedPrimitives:primitiveType(prim) indexCount:(NSUInteger)indexCount
                                    indexType:indexType ? MTLIndexTypeUInt32 : MTLIndexTypeUInt16
                                  indexBuffer:b.gpuAddress + (uint64_t)ibOffset
                            indexBufferLength:b.length - (NSUInteger)ibOffset
                                instanceCount:(NSUInteger)std::max(instances, 1) baseVertex:baseVertex
                                 baseInstance:(NSUInteger)baseInstance];
}

// params: drawCount x (indexCount, firstIndex, baseVertex), the frontend's interleaved multi-draw layout
EXPORT void mb_pass_multi_draw_indexed(void* pass, int prim, const int* params, int drawCount, int indexType, void* ib,
                                       int instances, int baseInstance) {
    Pass* p = (Pass*)pass;
    id<MTLBuffer> b = BORROW(id<MTLBuffer>, ib);
    size_t isz = indexType ? 4 : 2;
    for (int i = 0; i < drawCount; i++) {
        int count = params[i * 3], first = params[i * 3 + 1], base = params[i * 3 + 2];
        [p->enc drawIndexedPrimitives:primitiveType(prim) indexCount:(NSUInteger)count
                            indexType:indexType ? MTLIndexTypeUInt32 : MTLIndexTypeUInt16
                          indexBuffer:b.gpuAddress + (uint64_t)first * isz indexBufferLength:b.length - (NSUInteger)first * isz
                        instanceCount:(NSUInteger)std::max(instances, 1) baseVertex:base baseInstance:(NSUInteger)baseInstance];
    }
}

// params: drawCount x (vertexCount, firstVertex)
EXPORT void mb_pass_multi_draw(void* pass, int prim, const int* params, int drawCount, int instances, int baseInstance) {
    Pass* p = (Pass*)pass;
    for (int i = 0; i < drawCount; i++) {
        [p->enc drawPrimitives:primitiveType(prim) vertexStart:(NSUInteger)params[i * 2 + 1] vertexCount:(NSUInteger)params[i * 2]
                 instanceCount:(NSUInteger)std::max(instances, 1) baseInstance:(NSUInteger)baseInstance];
    }
}

// Metal 4 draws one indirect command per call: drawCount commands of `stride` bytes.
EXPORT void mb_pass_draw_indexed_indirect(void* pass, int prim, int indexType, void* ib, void* args, int64_t argOffset,
                                          int drawCount, int stride) {
    Pass* p = (Pass*)pass;
    id<MTLBuffer> b = BORROW(id<MTLBuffer>, ib);
    uint64_t a = BORROW(id<MTLBuffer>, args).gpuAddress + (uint64_t)argOffset;
    for (int i = 0; i < drawCount; i++) {
        [p->enc drawIndexedPrimitives:primitiveType(prim) indexType:indexType ? MTLIndexTypeUInt32 : MTLIndexTypeUInt16
                          indexBuffer:b.gpuAddress indexBufferLength:b.length indirectBuffer:a + (uint64_t)i * (uint64_t)stride];
    }
}

EXPORT void mb_pass_draw_indirect(void* pass, int prim, void* args, int64_t argOffset, int drawCount, int stride) {
    Pass* p = (Pass*)pass;
    uint64_t a = BORROW(id<MTLBuffer>, args).gpuAddress + (uint64_t)argOffset;
    for (int i = 0; i < drawCount; i++)
        [p->enc drawPrimitives:primitiveType(prim) indirectBuffer:a + (uint64_t)i * (uint64_t)stride];
}

// ---------------------------------------------------------------------------------------------
// Clears

// Clears whole levels of a texture (all levels when mip < 0) with load-action clears.
EXPORT void mb_clear_texture(void* frame, void* tex, int mip, float r, float g, float b, float a, double depth) {
    Frame* f = (Frame*)frame;
    @autoreleasepool {
        id<MTLTexture> t = BORROW(id<MTLTexture>, tex);
        bool isDepth = isDepthFormat(t.pixelFormat) || t.pixelFormat == MTLPixelFormatStencil8;
        NSUInteger first = mip < 0 ? 0 : (NSUInteger)mip, last = mip < 0 ? t.mipmapLevelCount : (NSUInteger)mip + 1;
        NSUInteger slices = t.textureType == MTLTextureTypeCube ? 6 : t.arrayLength;
        for (NSUInteger l = first; l < last; l++) {
            for (NSUInteger s = 0; s < slices; s++) {
                MTL4RenderPassDescriptor* rp = [MTL4RenderPassDescriptor new];
                if (isDepth) {
                    if (t.pixelFormat == MTLPixelFormatStencil8) {
                        rp.stencilAttachment.texture = t;
                        rp.stencilAttachment.level = l;
                        rp.stencilAttachment.slice = s;
                        rp.stencilAttachment.loadAction = MTLLoadActionClear;
                        rp.stencilAttachment.storeAction = MTLStoreActionStore;
                    } else {
                        setDepthAttachment(rp, t, (int)l, MTLLoadActionClear, depth);
                        rp.depthAttachment.slice = s;
                        rp.stencilAttachment.slice = s;
                    }
                } else {
                    rp.colorAttachments[0].texture = t;
                    rp.colorAttachments[0].level = l;
                    rp.colorAttachments[0].slice = s;
                    rp.colorAttachments[0].loadAction = MTLLoadActionClear;
                    rp.colorAttachments[0].clearColor = MTLClearColorMake(r, g, b, a);
                    rp.colorAttachments[0].storeAction = MTLStoreActionStore;
                }
                rp.renderTargetWidth = std::max<NSUInteger>(t.width >> l, 1);
                rp.renderTargetHeight = std::max<NSUInteger>(t.height >> l, 1);
                [beginEncoder(f, rp, @"clear") endEncoding];
            }
        }
    }
}

// Clears a region of a colour texture and a depth texture (either may be null).
EXPORT void mb_clear_region(void* frame, void* color, void* depth, int mip, int x, int y, int w, int h,
                            float r, float g, float b, float a, float depthValue) {
    Frame* f = (Frame*)frame;
    @autoreleasepool {
        MTL4RenderPassDescriptor* rp = [MTL4RenderPassDescriptor new];
        id<MTLTexture> c = color ? BORROW(id<MTLTexture>, color) : nil;
        id<MTLTexture> dt = depth ? BORROW(id<MTLTexture>, depth) : nil;
        if (c) {
            rp.colorAttachments[0].texture = c;
            rp.colorAttachments[0].level = (NSUInteger)mip;
            rp.colorAttachments[0].loadAction = MTLLoadActionLoad;
            rp.colorAttachments[0].storeAction = MTLStoreActionStore;
        }
        if (dt) setDepthAttachment(rp, dt, mip, MTLLoadActionLoad, 0.0);
        id<MTLTexture> ref = c ? c : dt;
        int tw = (int)std::max<NSUInteger>(ref.width >> mip, 1), th = (int)std::max<NSUInteger>(ref.height >> mip, 1);
        rp.renderTargetWidth = (NSUInteger)tw;
        rp.renderTargetHeight = (NSUInteger)th;
        id<MTL4RenderCommandEncoder> enc = beginEncoder(f, rp, @"clear region");
        [enc setRenderPipelineState:utilityPipeline(f->d, 1, c ? c.pixelFormat : MTLPixelFormatInvalid)];
        [enc setDepthStencilState:dt ? f->d->depthAlways : nil];
        int x0 = std::clamp(x, 0, tw), y0 = std::clamp(y, 0, th);
        int x1 = std::clamp(x + w, 0, tw), y1 = std::clamp(y + h, 0, th);
        if (x1 > x0 && y1 > y0) {
            [enc setScissorRect:(MTLScissorRect){(NSUInteger)x0, (NSUInteger)y0, (NSUInteger)(x1 - x0), (NSUInteger)(y1 - y0)}];
            float v[8] = {r, g, b, a, depthValue, 0, 0, 0};
            size_t off = 0;
            id<MTLBuffer> up = uploadAlloc(f, sizeof v, &off);
            memcpy((uint8_t*)up.contents + off, v, sizeof v);
            id<MTL4ArgumentTable> t = newTable(f->d);
            [t setAddress:up.gpuAddress + off atIndex:0];
            [enc setArgumentTable:t atStages:MTLRenderStageFragment];
            [enc drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
        }
        [enc endEncoding];
    }
}

// ---------------------------------------------------------------------------------------------
// Presentation (CAMetalLayer of the SDL window)

EXPORT void mb_layer_setup(void* dev, void* layerPtr) {
    Device* d = (Device*)dev;
    @autoreleasepool {
        CAMetalLayer* layer = BORROW(CAMetalLayer*, layerPtr);
        layer.device = d->device;
        layer.pixelFormat = MTLPixelFormatBGRA8Unorm;
        layer.framebufferOnly = YES;
        layer.maximumDrawableCount = 3;
        layer.opaque = YES;
        [d->queue addResidencySet:layer.residencySet];
    }
}

EXPORT void mb_layer_configure(void* layerPtr, int width, int height, int vsync) {
    @autoreleasepool {
        CAMetalLayer* layer = BORROW(CAMetalLayer*, layerPtr);
        layer.drawableSize = CGSizeMake(width, height);
        layer.displaySyncEnabled = vsync != 0;
    }
}

EXPORT void* mb_layer_next_drawable(void* layerPtr) {
    @autoreleasepool {
        id<CAMetalDrawable> d = [BORROW(CAMetalLayer*, layerPtr) nextDrawable];
        return d ? (void*)CFBridgingRetain(d) : nullptr;
    }
}

// Draws `src` (GL row order) into the drawable; the frame presents it once committed.
EXPORT void mb_present_blit(void* frame, void* drawablePtr, void* srcView, int width, int height) {
    Frame* f = (Frame*)frame;
    @autoreleasepool {
        id<CAMetalDrawable> drawable = BORROW(id<CAMetalDrawable>, drawablePtr);
        id<MTLTexture> target = drawable.texture;
        MTL4RenderPassDescriptor* rp = [MTL4RenderPassDescriptor new];
        rp.colorAttachments[0].texture = target;
        rp.colorAttachments[0].loadAction = MTLLoadActionDontCare;
        rp.colorAttachments[0].storeAction = MTLStoreActionStore;
        rp.renderTargetWidth = target.width;
        rp.renderTargetHeight = target.height;
        id<MTL4RenderCommandEncoder> enc = beginEncoder(f, rp, @"present");
        [enc setRenderPipelineState:utilityPipeline(f->d, 0, target.pixelFormat)];
        [enc setViewport:(MTLViewport){0, 0, (double)std::min<NSUInteger>(width, target.width),
                                       (double)std::min<NSUInteger>(height, target.height), 0, 1}];
        id<MTL4ArgumentTable> t = newTable(f->d);
        [t setTexture:BORROW(id<MTLTexture>, srcView).gpuResourceID atIndex:0];
        [enc setArgumentTable:t atStages:MTLRenderStageFragment];
        [enc drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
        [enc endEncoding];
        f->drawables.push_back(drawable);
    }
}

// ---------------------------------------------------------------------------------------------
// Autorelease pools for Java threads

EXPORT void* mb_pool_push(void) { return objc_autoreleasePoolPush(); }
EXPORT void mb_pool_pop(void* token) { objc_autoreleasePoolPop(token); }
