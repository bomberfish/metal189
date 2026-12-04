// metal189 modern: the engine (deferred lighting, shadows, sky, water, post, ray tracing)
// hosted by the Fabric backend. C ABI for metal189.engine.Eng (FFM).
//
// The engine renders the world into Minecraft's main target from inside the backend's frame,
// just before the "Main" pass: terrain comes from the engine's own sections (meshes captured
// as Minecraft compiles them), the camera and environment from Java. It draws with a GL-style
// projection; its depth is then converted into Minecraft's (reversed, zero-to-one), so what
// Minecraft draws afterwards (entities, particles, the hand) depth-tests against the world.
#import "engine.h"
#import "advanced.h"
#import "resources.h"
#import "raytrace.h"
#import "voxels.h"
#import "commands.h"
#import "m4.h"
#import "gpu_profiler.h"
#include <vector>

#define EXPORT extern "C" __attribute__((visibility("default")))
#define BORROW(type, p) ((__bridge type)(p))

using namespace m189;

extern "C" void* mb_device_handle_mtl(void* dev);
extern "C" void* mb_device_queue(void* dev);
extern "C" void* mb_device_compiler(void* dev);
extern "C" void* mb_frame_command_buffer(void* frame);

namespace {

bool g_ok = false;
id<MTLDepthStencilState> g_depthAlways = nil;
id<MTLTexture> g_depth = nil;                 // the engine's depth (GL convention)
id<MTLRenderPipelineState> g_convert = nil;   // engine depth -> Minecraft depth

NSString* const kConvertSource = @R"MSL(
#include <metal_stdlib>
using namespace metal;
struct VOut { float4 pos [[position]]; };
vertex VOut mh_fullscreen(uint vid [[vertex_id]]) {
    float2 p = float2((vid << 1) & 2, vid & 2);
    VOut o;
    o.pos = float4(p * 2.0 - 1.0, 0.0, 1.0);
    return o;
}
struct DOut { float depth [[depth(any)]]; };
// GL depth d (0..1 of NDC z -1..1) -> NDC z of Minecraft's projection: z = (zGl - beta) / alpha
fragment DOut mh_depth_convert(VOut in [[stage_in]], depth2d<float> src [[texture(0)]], constant float2& ab [[buffer(0)]]) {
    float d = src.read(uint2(in.pos.xy));
    DOut o;
    o.depth = saturate(((d * 2.0 - 1.0) - ab.y) / ab.x);
    return o;
}
)MSL";

bool initConvert() {
    if (g_convert) return true;
    MTL4LibraryDescriptor* ld = [MTL4LibraryDescriptor new];
    ld.source = kConvertSource;
    ld.name = @"metal189 depth convert";
    NSError* err = nil;
    id<MTLLibrary> lib = [m4::compiler() newLibraryWithDescriptor:ld error:&err];
    if (!lib) {
        log("depth convert: %s", err.localizedDescription.UTF8String);
        return false;
    }
    MTLRenderPipelineDescriptor* d = [MTLRenderPipelineDescriptor new];
    d.vertexFunction = m4::function(lib, @"mh_fullscreen", nil, &err);
    d.fragmentFunction = m4::function(lib, @"mh_depth_convert", nil, &err);
    g_convert = d.vertexFunction && d.fragmentFunction ? m4::renderPipeline(d, &err) : nil;
    if (!g_convert) log("depth convert pipeline: %s", err ? err.localizedDescription.UTF8String : "?");
    MTLDepthStencilDescriptor* ds = [MTLDepthStencilDescriptor new];
    ds.depthCompareFunction = MTLCompareFunctionAlways;
    ds.depthWriteEnabled = YES;
    g_depthAlways = [device() newDepthStencilStateWithDescriptor:ds];
    return g_convert != nil;
}

void ensureDepth(NSUInteger w, NSUInteger h) {
    if (g_depth && g_depth.width == w && g_depth.height == h) return;
    MTLTextureDescriptor* d = [MTLTextureDescriptor texture2DDescriptorWithPixelFormat:MTLPixelFormatDepth32Float width:w height:h mipmapped:NO];
    d.storageMode = MTLStorageModePrivate;
    d.usage = MTLTextureUsageRenderTarget | MTLTextureUsageShaderRead;
    g_depth = [device() newTextureWithDescriptor:d];
    g_depth.label = @"engine depth";
}

simd_float4x4 mat(const float* f) {
    simd_float4x4 m;
    memcpy(&m, f, sizeof m);
    return m;
}

// ---- moving geometry from Java (mobs in water): drawn by the engine like entities ----
constexpr int kGeoFormat = 9001;   // vertex layout id: position f32x3, colour u8x4, uv f32x2, lightmap i16x2, normal i8x3
constexpr int kGeoStride = 32;
constexpr int kGeoSlots = kFramesInFlight + 1;   // a buffer per frame in flight (and the one being written)
id<MTLBuffer> g_geoBuf[kGeoSlots];
int g_geoSlot = 0;
std::vector<AdvGeometry> g_geometry;   // this frame's draws (mv set at render)

void registerGeoFormat() {
    //                      kind, GL type, count, offset, normalised
    const int32_t attrs[] = {0, 0x1406, 3, 0, 0,    // position: float
                             1, 0x1401, 4, 12, 1,   // colour: unsigned byte
                             2, 0x1406, 2, 16, 0,   // uv: float
                             3, 0x1402, 2, 24, 0,   // lightmap: short (0..240)
                             4, 0x1400, 3, 28, 1};  // normal: byte
    formatRegister(kGeoFormat, kGeoStride, attrs, 5);
}

} // namespace

// ---------------------------------------------------------------------------------------------

EXPORT int mh_init(void* backendDevice, const void* metallib, int64_t size) {
    if (g_ok) return 1;
    @autoreleasepool {
        id<MTLDevice> dev = BORROW(id<MTLDevice>, mb_device_handle_mtl(backendDevice));
        id<MTL4CommandQueue> q = BORROW(id<MTL4CommandQueue>, mb_device_queue(backendDevice));
        id<MTL4Compiler> c = BORROW(id<MTL4Compiler>, mb_device_compiler(backendDevice));
        g_ok = engineInitHosted(dev, q, c, metallib, (size_t)size) && initConvert();
        if (g_ok) registerGeoFormat();
        return g_ok ? 1 : 0;
    }
}

EXPORT int mh_rt_supported() { return g_ok && engine().supportsRaytracing ? 1 : 0; }
EXPORT int mh_rt_accelerated() { return g_ok && engine().rtAccelerated ? 1 : 0; }

EXPORT void mh_set_enabled(int on) { advancedSetEnabled(on != 0); }
EXPORT void mh_set_features(uint32_t f) { advancedSetFeatures(f); }
EXPORT void mh_set_param(int key, int value) { advancedSetParam(key, value); }
EXPORT void mh_set_tuning(const float* v, int n) { advancedSetTuning(v, n); }
EXPORT void mh_set_tables(const uint8_t* materials, const uint8_t* emissions, const uint8_t* lightColors) {
    @autoreleasepool { advancedSetTables(materials, emissions, lightColors); }
}

// A texture of the backend (metal189.backend.MtlTexture) under an engine texture id (nullptr: forget it).
EXPORT void mh_texture(int texId, void* tex) {
    @autoreleasepool { textureExternal(texId, tex ? BORROW(id<MTLTexture>, tex) : nil); }
}

// LabPBR material atlases laid out like the block atlas, as engine texture ids (0: none).
EXPORT void mh_set_pbr(int normalTex, int specularTex) { advancedSetPbr(normalTex, specularTex); }

// A vertex layout Minecraft draws with (Java's EntityDraws reads it from the VertexFormat): attrs
// are {kind (0 position, 1 colour, 2 uv, 3 lightmap, 4 normal), GL type, count, offset, normalised}.
EXPORT void mh_register_format(int id, int stride, const int32_t* attrs, int count) { formatRegister(id, stride, attrs, count); }

// One of Minecraft's own draws, from its vertex buffer (a backend buffer: shared, resident): quads
// of `format` from byte `offset`, `vertexCount` vertices, textured with engine texture `tex`,
// flags as for mh_set_geometry. After mh_set_geometry, before mh_render.
EXPORT void mh_add_draw(void* vb, int64_t offset, int vertexCount, int format, int tex, int flags) {
    if (!g_ok || !vb || vertexCount < 4 || !layout(format)) return;
    AdvGeometry g{};
    g.vb = BORROW(id<MTLBuffer>, vb);
    g.vbOffset = (size_t)offset;
    g.format = format;
    g.prim = 7;   // GL_QUADS
    g.count = (uint32_t)vertexCount & ~3u;
    g.firstVertex = 0;
    g.indexedArena = false;
    g.texMat = matrix_identity_float4x4;
    g.tex = tex;
    uint32_t sampler[8] = {0x2600, 0x2600, 0x812F, 0x812F, 1000, 0, 0, 0};   // nearest, clamped (entity textures have no mips)
    float lodMin = -1000.f, lodMax = 1000.f, aniso = 1.f;
    memcpy(&sampler[5], &lodMin, 4);
    memcpy(&sampler[6], &lodMax, 4);
    memcpy(&sampler[7], &aniso, 4);
    memcpy(g.sampler, sampler, sizeof sampler);
    g.alphaTest = (flags & 1) != 0;
    g.alphaRef = 0.1f;
    g.cull = (flags & 2) != 0;
    g.cullFace = 0x405;
    g.frontFace = 0x901;
    g.shadowOnly = false;
    g.item.color = simd_make_float4(1, 1, 1, 1);
    g.item.normal = simd_make_float4(0, 1, 0, 0);
    g.item.lightmap = simd_make_float4(0, 0, 0, 0);   // (ray tracing reads each vertex's own light)
    g.item.alpha = simd_make_float4(0.1f, 4.0f /* GL_GREATER */, 0.0f, 0.0f);
    g.item.overlay = simd_make_float4(0, 0, 0, 0);
    g_geometry.push_back(g);
}

// This frame's moving geometry (Java's Geometry): `bytes` of format-9001 vertices at `data`
// (copied), in `count` draws of 5 ints {first vertex, vertex count, engine texture id, flags (1
// alpha-tested, 2 culled, 4 shadow and ray tracing only), 0}. Before mh_render.
EXPORT void mh_set_geometry(const void* data, int64_t bytes, const int32_t* draws, int count) {
    @autoreleasepool {
        g_geometry.clear();
        if (!g_ok || bytes <= 0 || count <= 0) return;
        g_geoSlot = (g_geoSlot + 1) % kGeoSlots;   // not one the GPU may still be reading
        if (!g_geoBuf[g_geoSlot] || g_geoBuf[g_geoSlot].length < (NSUInteger)bytes) {
            NSUInteger cap = std::max<NSUInteger>((NSUInteger)bytes + (NSUInteger)bytes / 2, 1u << 20);
            g_geoBuf[g_geoSlot] = [device() newBufferWithLength:cap options:MTLResourceStorageModeShared];
            g_geoBuf[g_geoSlot].label = @"moving geometry";
        }
        id<MTLBuffer> buf = g_geoBuf[g_geoSlot];
        memcpy(buf.contents, data, (size_t)bytes);
        for (int i = 0; i < count; i++) {
            const int32_t* r = &draws[(size_t)i * 5];
            if (r[1] < 4) continue;
            AdvGeometry g{};
            g.vb = buf;
            g.vbOffset = 0;
            g.format = kGeoFormat;
            g.prim = 7;   // GL_QUADS
            g.count = (uint32_t)r[1] & ~3u;
            g.firstVertex = (uint32_t)r[0];
            g.indexedArena = false;
            g.texMat = matrix_identity_float4x4;
            g.tex = r[2];
            uint32_t sampler[8] = {0x2702, 0x2600, 0x812F, 0x812F, 1000, 0, 0, 0};   // nearest, mipmapped, clamped
            float lodMin = -1000.f, lodMax = 1000.f, aniso = 1.f;
            memcpy(&sampler[5], &lodMin, 4);
            memcpy(&sampler[6], &lodMax, 4);
            memcpy(&sampler[7], &aniso, 4);
            memcpy(g.sampler, sampler, sizeof sampler);
            g.alphaTest = (r[3] & 1) != 0;
            g.alphaRef = 0.1f;
            g.cull = (r[3] & 2) != 0;
            g.cullFace = 0x405;    // GL_BACK
            g.frontFace = 0x901;   // GL_CCW
            g.shadowOnly = (r[3] & 4) != 0;   // the first-person player: shadow and ray tracing only
            g.item.color = simd_make_float4(1, 1, 1, 1);
            g.item.normal = simd_make_float4(0, 1, 0, 0);
            g.item.lightmap = simd_make_float4(0, 0, 0, 0);
            g.item.alpha = simd_make_float4(0.1f, 4.0f /* GL_GREATER */, 0.0f, (float)r[4]);
            g.item.overlay = simd_make_float4(0, 0, 0, 0);
            g_geometry.push_back(g);
        }
    }
}

// layer: 0 solid, 1 cutout (mipmapped), 2 cutout, 3 translucent. Vertices: Minecraft's block format
// (28 bytes), positions relative to the section origin (ox, oy, oz).
EXPORT void mh_section_upload(int sid, int layer, const void* data, int64_t bytes, int vertices, int ox, int oy, int oz) {
    @autoreleasepool { sectionUpload(sid, layer, data, (size_t)bytes, (uint32_t)vertices, ox, oy, oz); }
}

// The section's opaque full cubes (bit (y << 8) | (z << 4) | x of 128 words), whether a block in it
// gives light, and whether it holds tinted translucent blocks (stained glass, ice, slime).
EXPORT void mh_section_solid(int sid, const uint32_t* bits, int emits, int tinted) {
    sectionSolid(sid, bits, emits != 0, tinted != 0);
}

EXPORT void mh_section_delete(int sid) {
    @autoreleasepool { sectionDelete(sid); }
}

// Renders the world into `color` / `mcDepth` (the backend's textures) inside the backend's frame.
//   env:      an EnvCmd (commands.h), the projection GL-style
//   ids/offs: the visible sections, nearest first, with their origins relative to the camera
//   depthAB:  Minecraft depth from GL depth: NDC z = (zGl - b) / a
//   atlas:    engine texture id of the block atlas; samplers: GL sampling of the atlas per layer (8 ints each)
//   fog:      start, end, r, g, b, a
// Returns a token for mh_frame_done (called once the GPU has finished the frame), or nullptr.
EXPORT void* mh_render(void* frame, void* colorPtr, void* mcDepthPtr, const void* env, const int32_t* ids, const float* offs,
                       int count, const float* depthAB, int atlas, const uint32_t* samplers, const float* fog) {
    if (!g_ok || !advancedEnabled()) return nullptr;
    @autoreleasepool {
        id<MTLTexture> color = BORROW(id<MTLTexture>, colorPtr);
        id<MTLTexture> mcDepth = BORROW(id<MTLTexture>, mcDepthPtr);
        engineHostedFrame();
        M4Cmd* cmd = m4::wrap(BORROW(id<MTL4CommandBuffer>, mb_frame_command_buffer(frame)));
        cmd.label = @"metal189 world";
        profBeginFrame(cmd);
        encodePendingResourceWork(cmd);

        AdvWorld w;
        memcpy(&w.env, env, sizeof(EnvCmd));
        w.hasEnv = true;
        w.view = mat(w.env.view);
        w.proj = mat(w.env.proj);
        w.atlasTex = atlas;
        memcpy(w.layerSampler, samplers, sizeof w.layerSampler);
        w.fogStart = fog[0];
        w.fogEnd = fog[1];
        for (int i = 0; i < 4; i++) w.fogColor[i] = fog[2 + i];
        w.cullOn = true;
        for (int l = 0; l < 4; l++) w.terrain[l].reserve((size_t)count);
        for (int i = 0; i < count; i++) {
            const Section* s = section(ids[i]);
            if (!s) continue;
            AdvTerrainEntry e{(uint32_t)ids[i], offs[i * 3], offs[i * 3 + 1], offs[i * 3 + 2]};
            for (int l = 0; l < 3; l++) if (s->layers[l]) w.terrain[l].push_back(e);
        }
        // translucent terrain far to near
        for (int i = count - 1; i >= 0; i--) {
            const Section* s = section(ids[i]);
            if (s && s->layers[3]) w.terrain[3].push_back({(uint32_t)ids[i], offs[i * 3], offs[i * 3 + 1], offs[i * 3 + 2]});
        }

        // moving geometry: camera-relative, so the view (rotation, view bobbing) is its model-view
        for (AdvGeometry& g : g_geometry) {
            g.mv = w.view;
            g.normal = w.view;
            g.normal.columns[3] = simd_make_float4(0, 0, 0, 1);
            w.geometry.push_back(g);
        }
        g_geometry.clear();

        ensureDepth(color.width, color.height);
        advancedRender(cmd, w, color, g_depth);

        // Minecraft's depth from the engine's
        MTLRenderPassDescriptor* rp = [MTLRenderPassDescriptor renderPassDescriptor];
        rp.depthAttachment.texture = mcDepth;
        rp.depthAttachment.loadAction = MTLLoadActionDontCare;
        rp.depthAttachment.storeAction = MTLStoreActionStore;
        M4Render* e = [cmd renderCommandEncoderWithDescriptor:rp];
        e.label = @"depth for Minecraft";
        [e setRenderPipelineState:g_convert];
        [e setDepthStencilState:g_depthAlways];
        [e setFragmentTexture:g_depth atIndex:0];
        [e setFragmentBytes:depthAB length:sizeof(float) * 2 atIndex:0];
        [e drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
        [e endEncoding];

        profEndFrame(cmd);
        m4::finish(cmd);
        return (void*)CFBridgingRetain(cmd);
    }
}

EXPORT void mh_frame_done(void* token) {
    if (!token) return;
    @autoreleasepool {
        M4Cmd* cmd = (M4Cmd*)CFBridgingRelease(token);
        m4::completed(cmd);
    }
}

// Frees the ray tracing scene (ray tracing switched off).
EXPORT void mh_rt_release() {
    @autoreleasepool { rtRelease(); }
}
