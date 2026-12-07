// metal189: advanced (deferred PBR) world renderer interface.
#pragma once
#import "engine.h"
#import "commands.h"
#include "adv.h"
#include <vector>

namespace m189 {

struct AdvTerrainEntry {
    uint32_t section;
    float x, y, z;      // camera-relative section origin offset (vanilla preRenderChunk values)
};

// Engine texture ids Java registers the glint textures under (Minecraft's GlintSampler).
constexpr int kGlintTexArmor = 0x51FFFF00, kGlintTexItem = 0x51FFFF01;

// Captured non-terrain geometry routed into the G-buffer / shadow passes.
struct AdvGeometry {
    id<MTLBuffer> vb;
    uint32_t vbOffset;
    int format;
    uint32_t prim, count;
    uint32_t firstVertex;  // arena draws index absolute vertices
    bool indexedArena;
    simd_float4x4 mv;
    simd_float4x4 normal;
    simd_float4x4 texMat;
    int tex;
    uint32_t sampler[8];   // GL sampling parameters at draw time
    bool alphaTest;
    float alphaRef;
    bool cull;
    uint32_t cullFace, frontFace;
    bool shadowOnly;       // first-person camera entity: shadow map / ray tracing only
    uint8_t decal;         // a layer over the draw before it (same surface): 0 no, 1 blended onto the albedo
                           // (banner patterns), 2 alpha-tested (armor trims). Drawn last, not in shadows or RT
    uint8_t glint;         // enchantment glint: 0 none, 1 armor's, 2 an item's / entity's
    bool glintRtOnly;      // the glint only in ray tracing (Minecraft draws it in view)
    AdvItem item;
};

// Java's draw flags: 1 alpha-tested, 2 culled, 4 shadow and ray tracing only, 8 decal (over the
// draw before it), 16 armor glint, 32 item glint, 64 the glint in ray tracing only.
inline void advDrawFlags(AdvGeometry& g, int f) {
    g.alphaTest = (f & 1) != 0;
    g.cull = (f & 2) != 0;
    g.shadowOnly = (f & 4) != 0;
    g.decal = (f & 8) ? ((f & 1) ? 2 : 1) : 0;
    g.glint = (f & 16) ? 1 : (f & 32) ? 2 : 0;
    g.glintRtOnly = (f & 64) != 0;
}

struct AdvWorld {
    std::vector<AdvTerrainEntry> terrain[4];
    int atlasTex = 0;
    uint32_t layerSampler[4][8] = {};   // atlas sampling parameters per layer (vanilla toggles mipmaps for CUTOUT)
    std::vector<AdvGeometry> geometry;
    simd_float4x4 view, proj;
    EnvCmd env;
    bool hasEnv = false;
    float fogStart = 0, fogEnd = 1;
    float fogColor[4] = {0, 0, 0, 1};
    bool cullOn = true;
};

bool advancedEnabled();
bool advancedCloudsActive();   // the engine draws clouds itself (vanilla clouds are skipped)
void advancedSetEnabled(bool on);
void advancedSetFeatures(uint32_t flags);
void advancedSetTables(const uint8_t* materials, const uint8_t* emissions, const uint8_t* lightColors);
id<MTLBuffer> advancedLightColors();   // per block state: light colour (rgb) and level * 17 (a)
bool advancedFrameInterpolation();     // the frame interpolation setting
id<MTLBuffer> advancedMaterials();     // per block state: material class
// Runtime parameters (Pipeline.java OPT_*): 10 shadow resolution, 11 shadow distance,
// 12 exposure %, 13 bloom strength %, 14 release ray tracing resources, 15 waving foliage.
void advancedSetParam(int key, int value);
// LabPBR material atlases (texture ids, 0 = none) laid out like the block atlas.
void advancedSetPbr(int normalTex, int specularTex);
// Minecraft's rain heightmap around the camera: kRainMapSize^2 columns, column (x, z) at
// [(z & 255) * 256 + (x & 255)] in absolute block coordinates, each the height rain falls to
// (the block above the highest that blocks it); kRainUnknown where unknown (rain assumed).
// nullptr: none (sky light alone decides where it rains).
constexpr int kRainMapSize = 256;
constexpr int16_t kRainUnknown = -32768;
void advancedSetRainMap(const int16_t* heights);
// Continuous user settings (Pipeline.java TUNE_*), copied into AdvFrame every frame.
constexpr int kTuningValues = 96;
void advancedSetTuning(const float* values, int count);

// Lighting inputs of the last advanced frame, for draws the baseline executor replays on
// top of it in shaders mode (hand, particles, weather: ff_fragment's advLit variant).
struct AdvLitContext {
    bool valid = false;
    AdvFrame frame;
    id<MTLTexture> shadowMap, skyLut;   // shadowMap may be a 1x1 dummy when shadows are off
    id<MTLBuffer> exposure;
    id<MTLSamplerState> shadowCmp, linear;
};
const AdvLitContext& advancedLitContext();

// Renders the collected world into `color`/`depth` (GL row order).
void advancedRender(M4Cmd* cb, const AdvWorld& w, id<MTLTexture> color, id<MTLTexture> depth);

} // namespace m189
