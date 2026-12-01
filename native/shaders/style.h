// metal189: the look settings (Style page), shared by the deferred pipeline (adv.metal) and
// the forward-lit draws replayed over it (advlight.h): their tuning slots, the colour grades'
// tone curves and grading, and the painted sky's palette.
#pragma once
#include "adv.h"

// x: sky (0 physical, 1 painted), y: sun and moon (0 round, 1 square), z: clouds
// (0 volumetric, 1 blocky), w: pixel-locked lighting
#define STYLE_TUNE  fr.tune[19]
// x: colour grade (0 filmic, 1 vibrant, 2 soft)
#define STYLE_TUNE2 fr.tune[20]

static inline int styleGradeMode(constant AdvFrame& fr) { return int(STYLE_TUNE2.x + 0.5); }

static inline float styleLuma(float3 c) { return dot(c, float3(0.2126, 0.7152, 0.0722)); }

// HDR scene light to display light (0..1, linear) for a grade.
static inline float3 styleTonemap(float3 x, int grade) {
    x = max(x, 0.0);
    if (grade == 2) {
        // soft: about the filmic curve's toe (nights stay dark) but a long, gentle shoulder, so
        // bright skies and highlights roll off to pastel instead of clipping
        return 1.0 - exp(-2.6 * x * x / (x + 0.12));
    }
    // filmic (ACES fit, Narkowicz)
    const float a = 2.51, b = 0.03, c = 2.43, d = 0.59, e = 0.14;
    return saturate((x * (a * x + b)) / (x * (c * x + d) + e));
}

// The grade's own colour treatment, after the tone curve (linear in and out).
static inline float3 styleGrade(float3 c, int grade) {
    float luma = styleLuma(c);
    if (grade == 1) {
        // vibrant: muted colours gain more saturation than strong ones (no neon greens), light
        // tones lean warm and shadows cool
        float mx = max(c.r, max(c.g, c.b)), mn = min(c.r, min(c.g, c.b));
        float sat = (mx - mn) / max(mx, 1e-4);
        c = max(mix(float3(luma), c, 1.0 + 0.45 * (1.0 - sat)), 0.0);
        c *= mix(float3(0.98, 0.995, 1.03), float3(1.05, 1.0, 0.94), smoothstep(0.04, 0.5, luma));
    } else if (grade == 2) {
        // soft: slightly less saturated, warm, with a faint lift in the blacks
        c = mix(float3(luma), c, 0.9) * float3(1.03, 1.0, 0.96);
        c = c * 0.95 + 0.01;
    }
    return c;
}

// Painted sky (Sky: Painted): the hue of the sky in direction d for a sun at `sun`, with unit
// luminance. The physical model still decides how bright the sky is; this repaints its colour:
// a deep, saturated blue overhead paling towards the horizon, a golden-to-rose band around the
// sun at sunrise and sunset that turns violet away from it, and blue-violet nights.
static inline float3 paintedSkyHue(float3 d, float3 sun) {
    float up = saturate(d.y);
    float h = pow(1.0 - up, 2.5);                                   // 1 at the horizon
    float e = sun.y;
    float day = smoothstep(-0.10, 0.20, e);
    float dusk = exp(-(e * e) / (0.16 * 0.16));                     // sun near the horizon
    float2 sa = normalize(float2(sun.x, sun.z) + 1e-5), da = normalize(float2(d.x, d.z) + 1e-5);
    float toward = dot(sa, da) * 0.5 + 0.5;                         // 1 in the sun's direction

    float3 dayC = mix(float3(0.26, 0.46, 1.00), float3(0.64, 0.80, 1.00), h);
    float3 nightC = mix(float3(0.30, 0.33, 0.80), float3(0.42, 0.40, 0.78), h);
    float3 c = mix(nightC, dayC, day);
    // the sunset band: gold low near the sun, rose above it, violet on the far side
    float3 glow = mix(float3(1.00, 0.50, 0.20), float3(1.00, 0.55, 0.62), saturate(up * 3.0));
    glow = mix(float3(0.58, 0.42, 0.90), glow, smoothstep(0.15, 0.85, toward));
    float band = dusk * mix(0.35, 1.0, h) * mix(0.55, 1.0, toward);
    c = mix(c, glow, saturate(band));
    return c / max(styleLuma(c), 1e-4);
}
