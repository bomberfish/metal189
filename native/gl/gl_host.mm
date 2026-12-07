// metal189 gl: the engine hosted next to Minecraft 1.21.1's OpenGL renderer (Fabric and NeoForge).
// JNI for metal189.mc1211.engine.Natives (Java 21: no FFM).
//
// Minecraft keeps rendering with OpenGL. Each frame, before it would draw terrain, the engine
// renders the world (terrain, sky, clouds, water, lighting, ray tracing) with Metal into two
// IOSurfaces: colour (display-ready RGBA8) and depth (GL window depth as R32F). Once the GPU is
// done, composite() draws them into Minecraft's bound framebuffer with OpenGL: the colour, and
// the depth through gl_FragDepth, so what Minecraft draws afterwards (entities, block entities,
// particles, Create's Flywheel instances, the hand) depth-tests against the world.
//
// The projection is Minecraft's (GL convention), so the engine's depth already is Minecraft's.
#import "engine.h"
#import "advanced.h"
#import "resources.h"
#import "raytrace.h"
#import "voxels.h"
#import "commands.h"
#import "m4.h"
#import "gpu_profiler.h"
#import <IOSurface/IOSurface.h>
#import <OpenGL/OpenGL.h>
#import <OpenGL/CGLIOSurface.h>
#import <OpenGL/gl3.h>
#include <jni.h>
#include <vector>
#include <atomic>

#define JNI(ret, name) extern "C" JNIEXPORT ret JNICALL Java_metal189_mc1211_engine_Natives_##name

using namespace m189;

namespace {

bool g_ok = false;
id<MTLDevice> g_device = nil;

// ---- the shared surfaces ----
// One set of surfaces (colour, depth) per slot. Waiting for the GPU, only slot 0 is used: the
// engine draws it, the CPU waits until it is finished, GL composites it. Overlap Frames
// (g_pipelined) cycles three: the engine draws one while GL composites the one finished the frame
// before (so the world shows one frame late), and the third was composited two frames ago (its GL
// fence is waited for before the engine draws it again).
constexpr int kSlots = 3;
struct Slot {
    IOSurfaceRef colorSurf = nullptr, depthSurf = nullptr;
    id<MTLTexture> color = nil, depthOut = nil;   // Metal views of the surfaces
    GLuint glColor = 0, glDepth = 0;              // GL rectangle textures on the surfaces
    GLsync readDone = nullptr;                    // GL finished compositing it
};
struct Shared {
    int w = 0, h = 0;
    Slot slot[kSlots];
    id<MTLTexture> depth = nil;                   // the engine's depth attachment
    CGLContextObj glCtx = nullptr;
} g_s;
bool g_pipelined = false;   // Overlap Frames (setPipelined)
int g_lastWritten = -1;     // the slot of the last frame the engine drew (-1: none to show)
int g_show = -1;            // the slot composite shows this frame

id<MTLRenderPipelineState> g_depthCopy = nil;     // engine depth -> R32F surface

NSString* const kCopySource = @R"MSL(
#include <metal_stdlib>
using namespace metal;
struct VOut { float4 pos [[position]]; };
vertex VOut gh_fullscreen(uint vid [[vertex_id]]) {
    float2 p = float2((vid << 1) & 2, vid & 2);
    VOut o;
    o.pos = float4(p * 2.0 - 1.0, 0.0, 1.0);
    return o;
}
fragment float gh_depth_copy(VOut in [[stage_in]], depth2d<float> src [[texture(0)]]) {
    return src.read(uint2(in.pos.xy));
}
)MSL";

IOSurfaceRef makeSurface(int w, int h, int bpe, uint32_t format) {
    NSDictionary* p = @{
        (id)kIOSurfaceWidth: @(w), (id)kIOSurfaceHeight: @(h), (id)kIOSurfaceBytesPerElement: @(bpe),
        (id)kIOSurfacePixelFormat: @(format),
    };
    return IOSurfaceCreate((__bridge CFDictionaryRef)p);
}

// (GL objects of the current context only: render thread)
void releaseGl() {
    for (Slot& sl : g_s.slot) {
        if (sl.glColor || sl.glDepth) {
            GLuint t[2] = {sl.glColor, sl.glDepth};
            glDeleteTextures(2, t);
        }
        if (sl.readDone) glDeleteSync(sl.readDone);
        sl.glColor = sl.glDepth = 0;
        sl.readDone = nullptr;
    }
}

// The engine's frames on the GPU (its per-frame resources allow kFramesInFlight).
constexpr int kWorldInFlight = 2;
dispatch_semaphore_t g_inflight = dispatch_semaphore_create(kWorldInFlight);
M4Cmd* g_prevCmd = nil;   // the last world frame committed

// Every frame the engine committed has finished on the GPU.
void drainGpu() {
    for (int i = 0; i < kWorldInFlight; i++) dispatch_semaphore_wait(g_inflight, DISPATCH_TIME_FOREVER);
    for (int i = 0; i < kWorldInFlight; i++) dispatch_semaphore_signal(g_inflight);
}

bool makeSlot(Slot& sl, int w, int h) {
    sl.colorSurf = makeSurface(w, h, 4, 'BGRA');
    sl.depthSurf = makeSurface(w, h, 4, 0);
    if (!sl.colorSurf || !sl.depthSurf) return false;
    MTLTextureDescriptor* d = [MTLTextureDescriptor texture2DDescriptorWithPixelFormat:MTLPixelFormatRGBA8Unorm width:w height:h mipmapped:NO];
    d.usage = MTLTextureUsageRenderTarget | MTLTextureUsageShaderRead | MTLTextureUsageShaderWrite;
    d.storageMode = MTLStorageModeShared;
    sl.color = [g_device newTextureWithDescriptor:d iosurface:sl.colorSurf plane:0];   // GL reads it as BGRA: swizzled there
    d.pixelFormat = MTLPixelFormatR32Float;
    sl.depthOut = [g_device newTextureWithDescriptor:d iosurface:sl.depthSurf plane:0];
    sl.color.label = @"world (shared with GL)";
    sl.depthOut.label = @"world depth (shared with GL)";
    return sl.color && sl.depthOut;
}

void freeSlot(Slot& sl) {
    sl.color = sl.depthOut = nil;
    if (sl.colorSurf) CFRelease(sl.colorSurf);
    if (sl.depthSurf) CFRelease(sl.depthSurf);
    sl.colorSurf = sl.depthSurf = nullptr;
}

// (Re)creates the surfaces at the framebuffer's size. GL texture names are made on the render
// thread with Minecraft's context current (in composite).
// (render thread: a resize also releases the slots' GL textures, made again in composite)
bool ensureShared(int w, int h) {
    int slots = g_pipelined ? kSlots : 1;
    bool sized = g_s.w == w && g_s.h == h && g_s.depth;
    if (sized && g_s.slot[slots - 1].color) return true;
    if (!sized) {
        drainGpu();   // nothing on the GPU uses the old surfaces
        releaseGl();
        for (Slot& sl : g_s.slot) freeSlot(sl);
        g_s.depth = nil;
        g_s.w = w;
        g_s.h = h;
        g_lastWritten = -1;
        MTLTextureDescriptor* dd = [MTLTextureDescriptor texture2DDescriptorWithPixelFormat:MTLPixelFormatDepth32Float width:w height:h mipmapped:NO];
        dd.storageMode = MTLStorageModePrivate;
        dd.usage = MTLTextureUsageRenderTarget | MTLTextureUsageShaderRead;
        g_s.depth = [g_device newTextureWithDescriptor:dd];
        g_s.depth.label = @"engine depth";
        if (!g_s.depth) return false;
    }
    if (!g_pipelined && g_s.slot[1].color) {   // Overlap Frames turned off: the other slots go
        drainGpu();
        for (int i = 1; i < kSlots; i++) {
            Slot& sl = g_s.slot[i];
            if (sl.glColor && g_s.glCtx == CGLGetCurrentContext()) {
                GLuint t[2] = {sl.glColor, sl.glDepth};
                glDeleteTextures(2, t);
                if (sl.readDone) glDeleteSync(sl.readDone);
            }
            sl.glColor = sl.glDepth = 0;
            sl.readDone = nullptr;
            freeSlot(sl);
        }
        if (g_lastWritten > 0) g_lastWritten = -1;
    }
    for (int i = 0; i < slots; i++)
        if (!g_s.slot[i].color && !makeSlot(g_s.slot[i], w, h)) return false;
    return true;
}

bool initCopy() {
    if (g_depthCopy) return true;
    MTL4LibraryDescriptor* ld = [MTL4LibraryDescriptor new];
    ld.source = kCopySource;
    ld.name = @"metal189 gl host";
    NSError* err = nil;
    id<MTLLibrary> lib = [m4::compiler() newLibraryWithDescriptor:ld error:&err];
    if (!lib) {
        log("gl host shaders: %s", err.localizedDescription.UTF8String);
        return false;
    }
    MTLRenderPipelineDescriptor* d = [MTLRenderPipelineDescriptor new];
    d.vertexFunction = m4::function(lib, @"gh_fullscreen", nil, &err);
    d.fragmentFunction = m4::function(lib, @"gh_depth_copy", nil, &err);
    d.colorAttachments[0].pixelFormat = MTLPixelFormatR32Float;
    g_depthCopy = d.vertexFunction && d.fragmentFunction ? m4::renderPipeline(d, &err) : nil;
    if (!g_depthCopy) log("gl host depth copy: %s", err ? err.localizedDescription.UTF8String : "?");
    return g_depthCopy != nil;
}

simd_float4x4 mat(const float* f) {
    simd_float4x4 m;
    memcpy(&m, f, sizeof m);
    return m;
}

// ---- GL composite ----
GLuint g_prog = 0, g_vao = 0;
GLint g_uColor = -1, g_uDepth = -1, g_uHeight = -1;

const char* kVs = R"GLSL(#version 150
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
)GLSL";
// The engine draws GL-style (its targets are Minecraft's on 26.3: row 0 at the bottom), so
// the surfaces' rows already run as GL's. Colour bytes are RGBA, read as BGRA: swizzled back.
const char* kFs = R"GLSL(#version 150
uniform sampler2DRect worldColor;
uniform sampler2DRect worldDepth;
uniform float height;
out vec4 fragColor;
void main() {
    vec2 c = gl_FragCoord.xy;
    fragColor = vec4(texture(worldColor, c).bgr, 1.0);
    gl_FragDepth = texture(worldDepth, c).r;
}
)GLSL";

GLuint compile(GLenum type, const char* src) {
    GLuint s = glCreateShader(type);
    glShaderSource(s, 1, &src, nullptr);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char buf[1024];
        glGetShaderInfoLog(s, sizeof buf, nullptr, buf);
        log("gl composite shader: %s", buf);
    }
    return s;
}

bool initGl() {
    if (g_prog) return true;
    GLuint vs = compile(GL_VERTEX_SHADER, kVs), fs = compile(GL_FRAGMENT_SHADER, kFs);
    g_prog = glCreateProgram();
    glAttachShader(g_prog, vs);
    glAttachShader(g_prog, fs);
    glBindFragDataLocation(g_prog, 0, "fragColor");
    glLinkProgram(g_prog);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint ok = 0;
    glGetProgramiv(g_prog, GL_LINK_STATUS, &ok);
    if (!ok) {
        char buf[1024];
        glGetProgramInfoLog(g_prog, sizeof buf, nullptr, buf);
        log("gl composite program: %s", buf);
        glDeleteProgram(g_prog);
        g_prog = 0;
        return false;
    }
    g_uColor = glGetUniformLocation(g_prog, "worldColor");
    g_uDepth = glGetUniformLocation(g_prog, "worldDepth");
    g_uHeight = glGetUniformLocation(g_prog, "height");
    glGenVertexArrays(1, &g_vao);
    return true;
}

// GL rectangle textures on a slot's surfaces (again after a resize or a new context).
bool bindSurfaces(Slot& sl) {
    CGLContextObj ctx = CGLGetCurrentContext();
    if (!ctx) return false;
    if (ctx != g_s.glCtx) {
        g_s.glCtx = ctx;
        for (Slot& o : g_s.slot) {   // names of another context
            o.glColor = o.glDepth = 0;
            o.readDone = nullptr;
        }
        g_prog = 0;
        g_vao = 0;
    }
    if (sl.glColor) return true;
    GLint prevRect = 0;
    glGetIntegerv(GL_TEXTURE_BINDING_RECTANGLE, &prevRect);
    GLuint t[2];
    glGenTextures(2, t);
    sl.glColor = t[0];
    sl.glDepth = t[1];
    glBindTexture(GL_TEXTURE_RECTANGLE, sl.glColor);
    CGLError e1 = CGLTexImageIOSurface2D(ctx, GL_TEXTURE_RECTANGLE, GL_RGBA, g_s.w, g_s.h, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, sl.colorSurf, 0);
    glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glBindTexture(GL_TEXTURE_RECTANGLE, sl.glDepth);
    CGLError e2 = CGLTexImageIOSurface2D(ctx, GL_TEXTURE_RECTANGLE, GL_R32F, g_s.w, g_s.h, GL_RED, GL_FLOAT, sl.depthSurf, 0);
    glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_RECTANGLE, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glBindTexture(GL_TEXTURE_RECTANGLE, (GLuint)prevRect);
    if (e1 != kCGLNoError || e2 != kCGLNoError) {
        log("IOSurface textures: colour %d, depth %d", (int)e1, (int)e2);
        GLuint d[2] = {sl.glColor, sl.glDepth};
        glDeleteTextures(2, d);
        sl.glColor = sl.glDepth = 0;
        return false;
    }
    return true;
}

bool g_rendered = false;   // this frame's world is in the surfaces
std::atomic<double> g_gpuMsAsync{0.0};   // the last finished world frame's GPU time
double g_gpuMs = 0, g_encodeMs = 0, g_waitMs = 0;   // the last world frame: GPU time, CPU encoding, CPU waiting for the GPU

// ---- moving geometry from Java (Create's Flywheel instances): drawn by the engine like entities ----
constexpr int kGeoFormat = 9001;   // vertex layout id: position f32x3, colour u8x4, uv f32x2, lightmap i16x2, normal i8x3
constexpr int kGeoStride = 32;
id<MTLBuffer> g_geoBuf = nil;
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

JNI(jboolean, init)(JNIEnv* env, jclass, jstring metallibPath) {
    if (g_ok) return JNI_TRUE;
    @autoreleasepool {
        const char* path = env->GetStringUTFChars(metallibPath, nullptr);
        NSData* lib = [NSData dataWithContentsOfFile:[NSString stringWithUTF8String:path]];
        env->ReleaseStringUTFChars(metallibPath, path);
        if (!lib) {
            log("no shader library");
            return JNI_FALSE;
        }
        g_device = MTLCreateSystemDefaultDevice();
        if (!g_device || ![g_device supportsFamily:MTLGPUFamilyMetal4]) {
            log("no Metal 4 device");
            return JNI_FALSE;
        }
        g_ok = engineInitHosted(g_device, nil, nil, lib.bytes, lib.length) && initCopy();
        if (g_ok) registerGeoFormat();
        return g_ok ? JNI_TRUE : JNI_FALSE;
    }
}

JNI(jstring, deviceName)(JNIEnv* env, jclass) {
    return env->NewStringUTF(g_device ? g_device.name.UTF8String : "");
}

JNI(jboolean, rtSupported)(JNIEnv*, jclass) { return g_ok && engine().supportsRaytracing ? JNI_TRUE : JNI_FALSE; }
JNI(jboolean, rtAccelerated)(JNIEnv*, jclass) { return g_ok && engine().rtAccelerated ? JNI_TRUE : JNI_FALSE; }
JNI(void, setEnabled)(JNIEnv*, jclass, jboolean on) { advancedSetEnabled(on); }
JNI(void, setFeatures)(JNIEnv*, jclass, jint f) { advancedSetFeatures((uint32_t)f); }
JNI(void, setParam)(JNIEnv*, jclass, jint key, jint value) { advancedSetParam(key, value); }

JNI(void, setTuning)(JNIEnv* env, jclass, jfloatArray values) {
    jsize n = env->GetArrayLength(values);
    std::vector<float> v((size_t)n);
    env->GetFloatArrayRegion(values, 0, n, v.data());
    advancedSetTuning(v.data(), (int)n);
}

// Direct buffers: materials and emissions (65536 bytes), light colours (65536 * 4).
JNI(void, setTables)(JNIEnv* env, jclass, jobject mat, jobject emi, jobject col) {
    @autoreleasepool {
        advancedSetTables((const uint8_t*)env->GetDirectBufferAddress(mat), (const uint8_t*)env->GetDirectBufferAddress(emi),
                          (const uint8_t*)env->GetDirectBufferAddress(col));
    }
}

// layer: 0 solid, 1 cutout (mipmapped), 2 cutout, 3 translucent. Vertices: the engine's block
// format (28 bytes) at a native address, positions relative to the section origin.
JNI(void, sectionUpload)(JNIEnv*, jclass, jint sid, jint layer, jlong data, jlong bytes, jint vertices, jint ox, jint oy, jint oz) {
    @autoreleasepool { sectionUpload(sid, layer, (const void*)data, (size_t)bytes, (uint32_t)vertices, ox, oy, oz); }
}

JNI(void, sectionSolid)(JNIEnv*, jclass, jint sid, jlong bits, jboolean emits, jboolean tinted) {
    sectionSolid(sid, (const uint32_t*)bits, emits, tinted);
}

JNI(void, sectionDelete)(JNIEnv*, jclass, jint sid) {
    @autoreleasepool { sectionDelete(sid); }
}

// A Metal texture the engine samples (the block atlas, PBR atlases): RGBA8 with `levels` mips,
// shared storage so Java writes it directly (writeTexture). 0x0: forget it.
JNI(void, createTexture)(JNIEnv*, jclass, jint texId, jint w, jint h, jint levels) {
    @autoreleasepool {
        if (w <= 0 || h <= 0) {
            textureExternal(texId, nil);
            return;
        }
        MTLTextureDescriptor* d = [MTLTextureDescriptor texture2DDescriptorWithPixelFormat:MTLPixelFormatRGBA8Unorm width:w height:h mipmapped:levels > 1];
        d.mipmapLevelCount = (NSUInteger)std::max(1, (int)levels);
        d.storageMode = MTLStorageModeShared;
        d.usage = MTLTextureUsageShaderRead;
        id<MTLTexture> t = [g_device newTextureWithDescriptor:d];
        t.label = [NSString stringWithFormat:@"texture %d", (int)texId];
        textureExternal(texId, t);
    }
}

// RGBA8 pixels (rowBytes apart) into a region of one level. Frames do not overlap (render waits
// for the GPU), so the CPU write never races a read.
JNI(void, writeTexture)(JNIEnv*, jclass, jint texId, jint level, jint x, jint y, jint w, jint h, jlong pixels, jint rowBytes) {
    TexEntry* t = texture(texId);
    if (!t || !t->tex || w <= 0 || h <= 0) return;
    [t->tex replaceRegion:MTLRegionMake2D((NSUInteger)x, (NSUInteger)y, (NSUInteger)w, (NSUInteger)h) mipmapLevel:(NSUInteger)level
                withBytes:(const void*)pixels bytesPerRow:(NSUInteger)rowBytes];
}

// ---- the trackpad and mouse filter (src/pointer.mm) ----
extern "C" void m189PointerConfigure(const int32_t* v, int n);
extern "C" void m189PointerGrabbed(bool grabbed);
extern "C" void m189PointerStatus(float* out);
JNI(void, pointerConfigure)(JNIEnv* env, jclass, jintArray a) {
    jint n = env->GetArrayLength(a);
    std::vector<jint> v((size_t)n);
    env->GetIntArrayRegion(a, 0, n, v.data());
    m189PointerConfigure(v.data(), n);
}
JNI(void, pointerGrabbed)(JNIEnv*, jclass, jboolean g) { m189PointerGrabbed(g); }
JNI(void, pointerStatus)(JNIEnv* env, jclass, jfloatArray out) {
    float v[4];
    m189PointerStatus(v);
    env->SetFloatArrayRegion(out, 0, 4, v);
}

// Overlap Frames: the world drawn while GL composites the previous one (one frame late)
JNI(void, setPipelined)(JNIEnv*, jclass, jboolean on) { g_pipelined = on; }

JNI(void, setPbr)(JNIEnv*, jclass, jint normalTex, jint specularTex) { advancedSetPbr(normalTex, specularTex); }

// Minecraft's rain heightmap around the camera (advanced.h advancedSetRainMap); null: none.
JNI(void, setRainMap)(JNIEnv* env, jclass, jshortArray heights) {
    if (!heights || env->GetArrayLength(heights) < kRainMapSize * kRainMapSize) { advancedSetRainMap(nullptr); return; }
    jshort* h = (jshort*)env->GetPrimitiveArrayCritical(heights, nullptr);
    if (!h) return;
    advancedSetRainMap((const int16_t*)h);
    env->ReleasePrimitiveArrayCritical(heights, h, JNI_ABORT);
}

// This frame's moving geometry (Create's Flywheel instances), camera-relative quads in the 32-byte
// layout above at a native address; draws: per draw {first vertex, vertex count, texture id,
// flags (1 alpha test, 2 back-face culling), material id}. Drawn by the next render (G-buffer,
// shadow map, ray tracing), then forgotten.
JNI(void, setGeometry)(JNIEnv* env, jclass, jlong data, jlong bytes, jintArray drawsArr, jint drawCount) {
    @autoreleasepool {
        g_geometry.clear();
        if (!g_ok || bytes <= 0 || drawCount <= 0) return;
        if (!g_geoBuf || g_geoBuf.length < (NSUInteger)bytes) {
            NSUInteger cap = std::max<NSUInteger>((NSUInteger)bytes + (NSUInteger)bytes / 2, 1u << 20);
            g_geoBuf = [g_device newBufferWithLength:cap options:MTLResourceStorageModeShared];
            g_geoBuf.label = @"moving geometry";
        }
        memcpy(g_geoBuf.contents, (const void*)data, (size_t)bytes);
        std::vector<int32_t> d((size_t)drawCount * 5);
        env->GetIntArrayRegion(drawsArr, 0, drawCount * 5, d.data());
        for (int i = 0; i < drawCount; i++) {
            const int32_t* r = &d[(size_t)i * 5];
            if (r[1] < 4) continue;
            AdvGeometry g{};
            g.vb = g_geoBuf;
            g.vbOffset = 0;
            g.format = kGeoFormat;
            g.prim = 7;   // GL_QUADS
            g.count = (uint32_t)r[1] & ~3u;
            g.firstVertex = (uint32_t)r[0];
            g.indexedArena = false;
            g.texMat = matrix_identity_float4x4;
            g.tex = r[2];
            const uint32_t sampler[8] = {0x2702, 0x2600, 0x812F, 0x812F, 1000, 0, 0, 0};   // nearest, mipmapped, clamped
            memcpy(g.sampler, sampler, sizeof sampler);
            float lodMin = -1000.f, lodMax = 1000.f, aniso = 1.f;
            memcpy(&g.sampler[5], &lodMin, 4);
            memcpy(&g.sampler[6], &lodMax, 4);
            memcpy(&g.sampler[7], &aniso, 4);
            advDrawFlags(g, r[3]);
            g.alphaRef = 0.1f;
            g.cullFace = 0x405;    // GL_BACK
            g.frontFace = 0x901;   // GL_CCW
            g.item.color = simd_make_float4(1, 1, 1, 1);
            g.item.normal = simd_make_float4(0, 1, 0, 0);
            g.item.lightmap = simd_make_float4(0, 0, 0, 0);
            g.item.alpha = simd_make_float4(0.1f, 4.0f /* GL_GREATER */, 0.0f, (float)r[4]);
            g.item.overlay = simd_make_float4(0, 0, 0, 0);
            g_geometry.push_back(g);
        }
    }
}

// Renders the world into the shared surfaces (w x h, Minecraft's framebuffer) and waits for the
// GPU. env: an EnvCmd (commands.h, direct buffer) with Minecraft's projection; ids/offs: the
// visible sections nearest first and their origins relative to the camera; atlas: engine texture
// id of the block atlas; samplers: GL sampling of it per layer (8 ints each); fog: start, end, rgba.
JNI(jboolean, render)(JNIEnv* env, jclass, jobject envBuf, jintArray idsArr, jfloatArray offsArr, jint count, jint atlas,
                      jintArray samplersArr, jfloatArray fogArr, jint w, jint h) {
    g_rendered = false;
    if (!g_ok || !advancedEnabled() || w <= 0 || h <= 0) {
        g_lastWritten = -1;   // (when it draws again, nothing old is shown)
        return JNI_FALSE;
    }
    @autoreleasepool {
        if (!ensureShared(w, h)) {
            g_lastWritten = -1;
            return JNI_FALSE;
        }
        std::vector<int32_t> ids((size_t)std::max(count, 0));
        std::vector<float> offs((size_t)std::max(count, 0) * 3);
        if (count > 0) {
            env->GetIntArrayRegion(idsArr, 0, count, ids.data());
            env->GetFloatArrayRegion(offsArr, 0, count * 3, offs.data());
        }
        uint32_t samplers[32];
        env->GetIntArrayRegion(samplersArr, 0, 32, (jint*)samplers);
        float fog[6];
        env->GetFloatArrayRegion(fogArr, 0, 6, fog);

        // Overlap Frames, with a finished frame to show: the engine draws the next slot while GL
        // composites the last one. Otherwise slot 0 (or the first frame), waited for below.
        bool overlap = g_pipelined && g_lastWritten >= 0;
        int write = g_pipelined ? (g_lastWritten + 1) % kSlots : 0;
        Slot& ws = g_s.slot[write];
        double tw = CACurrentMediaTime();
        dispatch_semaphore_wait(g_inflight, DISPATCH_TIME_FOREVER);   // per-frame engine resources free
        if (ws.readDone) {   // GL finished compositing this slot (two frames ago: normally long done)
            glClientWaitSync(ws.readDone, GL_SYNC_FLUSH_COMMANDS_BIT, 1000000000ull);
            glDeleteSync(ws.readDone);
            ws.readDone = nullptr;
        }
        double t0 = CACurrentMediaTime();
        double slotWait = (t0 - tw) * 1000.0;
        engineHostedFrame();
        M4Cmd* cmd = [m4::mainQueue() commandBuffer];
        cmd.label = @"metal189 world";
        profBeginFrame(cmd);
        encodePendingResourceWork(cmd);
        // METAL189_DEBUG_RACE=1: the surface starts each frame magenta, so GL reading it before
        // the engine finished writing it shows on screen (tests of the GL/Metal ordering)
        static int race = -1;
        if (race < 0) {
            const char* e = getenv("METAL189_DEBUG_RACE");
            race = e && *e == '1';
            if (race) log("debug: world surface cleared to magenta each frame");
        }
        if (race) {
            MTLRenderPassDescriptor* rc = [MTLRenderPassDescriptor renderPassDescriptor];
            rc.colorAttachments[0].texture = ws.color;
            rc.colorAttachments[0].loadAction = MTLLoadActionClear;
            rc.colorAttachments[0].clearColor = MTLClearColorMake(1, 0, 1, 1);
            rc.colorAttachments[0].storeAction = MTLStoreActionStore;
            M4Render* ce = [cmd renderCommandEncoderWithDescriptor:rc];
            ce.label = @"debug: magenta";
            [ce endEncoding];
        }

        AdvWorld wd;
        memcpy(&wd.env, env->GetDirectBufferAddress(envBuf), sizeof(EnvCmd));
        wd.hasEnv = true;
        wd.view = mat(wd.env.view);
        wd.proj = mat(wd.env.proj);
        wd.atlasTex = atlas;
        memcpy(wd.layerSampler, samplers, sizeof wd.layerSampler);
        wd.fogStart = fog[0];
        wd.fogEnd = fog[1];
        for (int i = 0; i < 4; i++) wd.fogColor[i] = fog[2 + i];
        wd.cullOn = true;
        for (int l = 0; l < 4; l++) wd.terrain[l].reserve((size_t)count);
        for (int i = 0; i < count; i++) {
            const Section* s = section(ids[(size_t)i]);
            if (!s) continue;
            AdvTerrainEntry e{(uint32_t)ids[(size_t)i], offs[(size_t)i * 3], offs[(size_t)i * 3 + 1], offs[(size_t)i * 3 + 2]};
            for (int l = 0; l < 3; l++) if (s->layers[l]) wd.terrain[l].push_back(e);
        }
        for (int i = count - 1; i >= 0; i--) {   // translucent terrain far to near
            const Section* s = section(ids[(size_t)i]);
            if (s && s->layers[3]) wd.terrain[3].push_back({(uint32_t)ids[(size_t)i], offs[(size_t)i * 3], offs[(size_t)i * 3 + 1], offs[(size_t)i * 3 + 2]});
        }

        // moving geometry: camera-relative, so the view (rotation, view bobbing) is its model-view
        for (AdvGeometry& g : g_geometry) {
            g.mv = wd.view;
            g.normal = wd.view;
            g.normal.columns[3] = simd_make_float4(0, 0, 0, 1);
            wd.geometry.push_back(g);
        }
        g_geometry.clear();

        advancedRender(cmd, wd, ws.color, g_s.depth);

        MTLRenderPassDescriptor* rp = [MTLRenderPassDescriptor renderPassDescriptor];
        rp.colorAttachments[0].texture = ws.depthOut;
        rp.colorAttachments[0].loadAction = MTLLoadActionDontCare;
        rp.colorAttachments[0].storeAction = MTLStoreActionStore;
        M4Render* e = [cmd renderCommandEncoderWithDescriptor:rp];
        e.label = @"depth for Minecraft";
        [e setRenderPipelineState:g_depthCopy];
        [e setFragmentTexture:g_s.depth atIndex:0];
        [e drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
        [e endEncoding];

        profEndFrame(cmd);
        double t1 = CACurrentMediaTime();
        dispatch_semaphore_t sem = g_inflight;
        [cmd addCompletedHandler:^(M4Cmd* b) {
            if (b.status == MTLCommandBufferStatusError) log("world frame failed: %s", b.error.localizedDescription.UTF8String);
            g_gpuMsAsync.store(b.GPUEndTime > b.GPUStartTime ? (b.GPUEndTime - b.GPUStartTime) * 1000.0 : 0.0);
            dispatch_semaphore_signal(sem);
        }];
        [cmd commit];
        // GL cannot wait for Metal 4 work on the GPU (it reads surfaces as they are): it composites
        // only a slot the CPU saw finish. Overlapping, that is the previous frame's: this one was
        // encoded and queued while that one ran, and is waited for only now.
        if (overlap && g_prevCmd) [g_prevCmd waitUntilCompleted];
        else [cmd waitUntilCompleted];
        g_prevCmd = cmd;
        g_show = overlap ? g_lastWritten : write;
        g_lastWritten = write;
        double t2 = CACurrentMediaTime();
        g_encodeMs = (t1 - t0) * 1000.0;
        g_waitMs = slotWait + (t2 - t1) * 1000.0;
        g_gpuMs = g_gpuMsAsync.load();   // the last finished frame's
        g_rendered = true;
        return JNI_TRUE;
    }
}

// Draws the rendered world into the bound framebuffer (colour and depth), restoring the GL state
// it touches: Minecraft caches its GL state, so nothing may change behind its back.
JNI(jboolean, composite)(JNIEnv*, jclass) {
    if (!g_rendered) return JNI_FALSE;
    @autoreleasepool {
        if (g_show < 0) return JNI_FALSE;
        Slot& sl = g_s.slot[g_show];
        if (!bindSurfaces(sl) || !initGl()) return JNI_FALSE;
        GLint prog, vao, active, rect0, rect1, depthFunc, viewport[4];
        GLboolean depthTest, depthMask, blend, cull, scissor, colorMask[4], stencil;
        glGetIntegerv(GL_CURRENT_PROGRAM, &prog);
        glGetIntegerv(GL_VERTEX_ARRAY_BINDING, &vao);
        glGetIntegerv(GL_ACTIVE_TEXTURE, &active);
        glGetIntegerv(GL_DEPTH_FUNC, &depthFunc);
        glGetIntegerv(GL_VIEWPORT, viewport);
        depthTest = glIsEnabled(GL_DEPTH_TEST);
        blend = glIsEnabled(GL_BLEND);
        cull = glIsEnabled(GL_CULL_FACE);
        scissor = glIsEnabled(GL_SCISSOR_TEST);
        stencil = glIsEnabled(GL_STENCIL_TEST);
        glGetBooleanv(GL_DEPTH_WRITEMASK, &depthMask);
        glGetBooleanv(GL_COLOR_WRITEMASK, colorMask);
        glActiveTexture(GL_TEXTURE0);
        glGetIntegerv(GL_TEXTURE_BINDING_RECTANGLE, &rect0);
        glActiveTexture(GL_TEXTURE1);
        glGetIntegerv(GL_TEXTURE_BINDING_RECTANGLE, &rect1);

        glViewport(0, 0, g_s.w, g_s.h);
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(GL_ALWAYS);
        glDepthMask(GL_TRUE);
        glDisable(GL_BLEND);
        glDisable(GL_CULL_FACE);
        glDisable(GL_SCISSOR_TEST);
        glDisable(GL_STENCIL_TEST);
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
        glUseProgram(g_prog);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_RECTANGLE, sl.glColor);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_RECTANGLE, sl.glDepth);
        glUniform1i(g_uColor, 0);
        glUniform1i(g_uDepth, 1);
        glUniform1f(g_uHeight, (float)g_s.h);
        glBindVertexArray(g_vao);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        if (sl.readDone) glDeleteSync(sl.readDone);
        sl.readDone = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);   // the engine may draw this slot again after it

        glBindVertexArray((GLuint)vao);
        glBindTexture(GL_TEXTURE_RECTANGLE, (GLuint)rect1);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_RECTANGLE, (GLuint)rect0);
        glActiveTexture((GLenum)active);
        glUseProgram((GLuint)prog);
        glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        glDepthFunc((GLenum)depthFunc);
        glDepthMask(depthMask);
        glColorMask(colorMask[0], colorMask[1], colorMask[2], colorMask[3]);
        (depthTest ? glEnable : glDisable)(GL_DEPTH_TEST);
        (blend ? glEnable : glDisable)(GL_BLEND);
        (cull ? glEnable : glDisable)(GL_CULL_FACE);
        (scissor ? glEnable : glDisable)(GL_SCISSOR_TEST);
        (stencil ? glEnable : glDisable)(GL_STENCIL_TEST);
        return JNI_TRUE;
    }
}

// The last world frame's timings (ms): GPU, CPU encoding, CPU waiting for the GPU.
JNI(void, frameTimes)(JNIEnv* env, jclass, jdoubleArray out) {
    double t[3] = {g_gpuMs, g_encodeMs, g_waitMs};
    env->SetDoubleArrayRegion(out, 0, 3, t);
}

// Frees the ray tracing scene (ray tracing switched off).
JNI(void, rtRelease)(JNIEnv*, jclass) {
    @autoreleasepool { rtRelease(); }
}
