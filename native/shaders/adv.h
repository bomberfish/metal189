// metal189 advanced pipeline: shared structures.
#pragma once
#include "ff.h"

// Per-frame constants for the advanced passes. All "view" quantities are in
// Minecraft's eye space (the camera transform recorded at terrain setup).
struct AdvFrame {
    m189_float4x4 proj;          // world projection (GL clip conventions, before the Metal z fix-up)
    m189_float4x4 invProj;
    m189_float4x4 view;          // eye-from-world (world = relative to camera position)
    m189_float4x4 invView;
    m189_float4x4 shadowViewProj; // shadow clip-from-world (Metal clip space)
    m189_float4 sunDirView;      // xyz: towards the sun, eye space; w: sun visible weight (0 night)
    m189_float4 moonDirView;
    m189_float4 sunDirWorld;
    m189_float4 sunColor;        // rgb radiance, a: shadow strength
    m189_float4 moonColor;
    m189_float4 skyZenith;       // rgb
    m189_float4 skyHorizon;      // rgb
    m189_float4 ambient;         // rgb: sky ambient irradiance at full skylight
    m189_float4 blockLight;      // rgb: torch light colour, a: curve exponent
    m189_float4 fog;             // x: start, y: end, z: density (rain), w: in-fluid
    m189_float4 fogColor;
    m189_float4 params;          // x: time seconds, y: rain, z: exposure, w: shadow distance
    m189_float4 screen;          // x: width, y: height, z: 1/width, w: 1/height
    m189_float4 camera;          // xyz: camera position (x and z mod 1024 blocks, for world-space noise), w: star brightness
    m189_uint4 flags;            // x: feature bits, y: dimension, z: frame index, w: debug view
    m189_float4 rtCam;           // xyz: camera position in ray tracing space (relative to the TLAS origin)
    m189_float4 post;            // x: bloom strength (1 = default), y: cloud history valid, z: hand light level
    m189_float4 jitter;          // xy: sub-pixel projection jitter (GL NDC units), z: ground wetness (lags the rain), w: unused
    m189_float4x4 prevViewProj;  // previous frame's proj * view (GL clip, unjittered)
    m189_float4 taa;             // xyz: camera position minus previous camera position, w: history valid
    m189_float4 moon;            // x: illuminated fraction (phase), y: lit side (+1 waxing, -1 waning)
    m189_float4 tune[24];        // user settings (Pipeline.java TUNE_*), see the TUNE_ accessors below
    m189_int4 voxel;             // world-space reflection volume: xyz origin mod N (texel wrap), w N
    m189_float4 voxCam;          // xyz: camera position relative to the volume's min corner (blocks)
};

#define ADV_SHADOWS   (1u << 0)
#define ADV_BLOOM     (1u << 1)
#define ADV_SKY       (1u << 2)
#define ADV_WATER     (1u << 3)
#define ADV_SSAO      (1u << 4)
#define ADV_PCSS      (1u << 5)
#define ADV_RT_SHADOW (1u << 6)
#define ADV_RT_REFL   (1u << 7)
#define ADV_TAA       (1u << 8)
#define ADV_CLOUDS    (1u << 9)
#define ADV_VOLUMETRIC (1u << 10)
#define ADV_AUTOEXP   (1u << 11)
#define ADV_PBR       (1u << 12)   // LabPBR material atlases bound
#define ADV_RT_AO     (1u << 13)
#define ADV_RT_GI     (1u << 14)
#define ADV_RT_ENTITIES (1u << 15) // engine-set: this frame's entity acceleration structure is bound
#define ADV_WATER_SHADOW (1u << 16) // engine-set: the water shadow map (water surfaces in light space) is valid
#define ADV_WSR          (1u << 17) // engine-set: the voxel volume for world-space reflections is bound
#define ADV_WSGI         (1u << 18) // engine-set: global illumination from the voxel volume (giTex)
#define ADV_GLASS_SHADOW (1u << 19) // engine-set: the glass shadow map (tinted translucents in light space) is valid
#define ADV_COLORED_LIGHT (1u << 20) // engine-set: coloured block light spread through the voxel volume is bound
#define ADV_RT_BLOCK     (1u << 21) // ray-traced block light (lights from the voxel volume, shadow rays)
#define ADV_RT_SKY       (1u << 22) // ray-traced sky light: sky visibility from the GI rays replaces the lightmap's

// Ray-traced block light: the light-giving blocks of the voxel volume (voxels.mm), and per
// 8-block cell of it the ones that can reach the cell, strongest first.
#define RT_LIGHT_CELL     8
#define RT_LIGHT_CELLS    16     // per axis (128-block volume)
#define RT_LIGHTS_PER_CELL 24
#define RT_LIGHT_CAP      16384

struct RtLight {
    m189_float4 pos;     // xyz: the block's centre, volume coordinates (blocks from the volume's min corner)
    m189_float4 color;   // rgb: colour times level / 15, w: level (0..15)
};

// Per-item data for G-buffer/shadow draws of captured (non-terrain) geometry.
struct AdvItem {
    m189_float4 color;      // current colour (when the layout has none)
    m189_float4 normal;     // current normal (when the layout has none), w unused
    m189_float4 lightmap;   // xy: current lightmap coords (0..240) for layouts without them
    m189_float4 alpha;      // x: alpha ref, y: alpha func (GL enum - 0x200), z: emissive, w: material id
    m189_float4 overlay;    // rgb: colour the albedo is blended towards (hurt flash, creeper flash), a: amount
};
