//============================================================================================================
//
//
//                  Copyright (c) 2025, Qualcomm Innovation Center, Inc. All rights reserved.
//                              SPDX-License-Identifier: BSD-3-Clause
//
//============================================================================================================
// Adapted from the official SGSR1 mobile shader, not SGSR2 temporal upscaling.
// Source: https://github.com/SnapdragonGameStudios/snapdragon-gsr/blob/d926f074bcb9d714e179f1ce0fcb9ee2eeb5074e/sgsr/v1/include/glsl/sgsr1_shader_mobile.frag
// Full upstream license and adaptation details: LICENSE and NOTICE.md beside this include.

#ifndef WINLATOR_SGSR1_GLSL
#define WINLATOR_SGSR1_GLSL

float sgsr1FastLanczos2(float x)
{
    float wA = x - 4.0;
    float wB = x * wA - wA;
    wA *= wA;
    return wB * wA;
}

vec2 sgsr1WeightY(float dx, float dy, float c, float std)
{
    float x = ((dx * dx) + (dy * dy)) * 0.55 + clamp(abs(c) * std, 0.0, 1.0);
    float w = sgsr1FastLanczos2(x);
    return vec2(w, w * c);
}

// Match textureGather's (lower-left, lower-right, upper-right, upper-left)
// component order in increasing Vulkan texture Y. A boundary lies between
// texel centers; its footprint is [boundary - 1, boundary] in each axis.
vec4 sgsr1GatherGreen(sampler2D source, ivec2 boundary, ivec2 contentExtent, vec2 backingRcp)
{
    ivec2 lower = boundary - ivec2(1);
    if (all(greaterThanEqual(lower, ivec2(0))) && all(lessThan(boundary, contentExtent))) {
        // Only use a hardware gather when all four texel centers are in the
        // content region. Clamping the gather UV alone would still read padding.
        return textureGather(source, vec2(boundary) * backingRcp, 1);
    }

    ivec2 last = contentExtent - ivec2(1);
    return vec4(
        texelFetch(source, clamp(lower + ivec2(0, 1), ivec2(0), last), 0).g,
        texelFetch(source, clamp(lower + ivec2(1, 1), ivec2(0), last), 0).g,
        texelFetch(source, clamp(lower + ivec2(1, 0), ivec2(0), last), 0).g,
        texelFetch(source, clamp(lower, ivec2(0), last), 0).g);
}

// source: normalized-coordinate SDR sampler2D, linear filtering, mip level 0,
//         anisotropy disabled. No particular sampler address mode is required.
// uv: normalized within the content region (finite values; clamped at its edges).
// sourceSize: integer content width/height at texel (0,0), each >= 1 and <=
//             textureSize(source, 0). Right/bottom backing padding is supported.
// Returns SGSR1-upscaled RGB and the unmodified alpha of the base color sample.
// The caller selects this function only when actually enlarging the source.
vec4 sgsr1Upscale(sampler2D source, vec2 uv, vec2 sourceSize, float sharpness)
{
    ivec2 backingExtent = textureSize(source, 0);
    ivec2 contentExtent = ivec2(clamp(floor(sourceSize), vec2(1.0), vec2(backingExtent)));
    vec2 contentSize = vec2(contentExtent);
    vec2 backingRcp = 1.0 / vec2(backingExtent);

    // Clamp the filtered base sample to the first/last content texel centers,
    // then convert content coordinates to normalized backing-texture UV.
    vec2 samplePixel = clamp(uv * contentSize, vec2(0.5), contentSize - vec2(0.5));
    vec4 color = textureLod(source, samplePixel * backingRcp, 0.0);

    // Retain the official shader's pixel phase and 12-tap neighborhood.
    // OperationMode = 1 uses green for edge/luma estimation, not source alpha.
    vec2 imgCoord = samplePixel + vec2(-0.5, 0.5);
    vec2 imgCoordPixel = floor(imgCoord);
    ivec2 boundary = ivec2(imgCoordPixel);
    vec2 pl = imgCoord - imgCoordPixel;
    vec4 left = sgsr1GatherGreen(source, boundary, contentExtent, backingRcp);

    float edgeVote = abs(left.z - left.y) + abs(color.g - left.y) + abs(color.g - left.z);
    if (edgeVote <= 8.0 / 255.0) return color;

    vec4 right = sgsr1GatherGreen(source, boundary + ivec2(2, 0), contentExtent, backingRcp);
    vec4 upDown;
    upDown.xy = sgsr1GatherGreen(source, boundary + ivec2(1, -1), contentExtent, backingRcp).wz;
    upDown.zw = sgsr1GatherGreen(source, boundary + ivec2(1, 1), contentExtent, backingRcp).yx;

    float mean = (left.y + left.z + right.x + right.w) * 0.25;
    left -= vec4(mean);
    right -= vec4(mean);
    upDown -= vec4(mean);
    float centeredGreen = color.g - mean;

    float sum = ((((abs(left.x) + abs(left.y)) + abs(left.z)) + abs(left.w))
        + (((abs(right.x) + abs(right.y)) + abs(right.z)) + abs(right.w)))
        + (((abs(upDown.x) + abs(upDown.y)) + abs(upDown.z)) + abs(upDown.w));
    // Keep flat/degenerate neighborhoods finite. These guards do not replace
    // the official Lanczos weights or their adaptive sharpening operation.
    if (!(sum > 1.0e-6)) return color;
    float std = 2.181818 / sum;

    vec2 aWY = sgsr1WeightY(pl.x, pl.y + 1.0, upDown.x, std);
    aWY += sgsr1WeightY(pl.x - 1.0, pl.y + 1.0, upDown.y, std);
    aWY += sgsr1WeightY(pl.x - 1.0, pl.y - 2.0, upDown.z, std);
    aWY += sgsr1WeightY(pl.x, pl.y - 2.0, upDown.w, std);
    aWY += sgsr1WeightY(pl.x + 1.0, pl.y - 1.0, left.x, std);
    aWY += sgsr1WeightY(pl.x, pl.y - 1.0, left.y, std);
    aWY += sgsr1WeightY(pl.x, pl.y, left.z, std);
    aWY += sgsr1WeightY(pl.x + 1.0, pl.y, left.w, std);
    aWY += sgsr1WeightY(pl.x - 1.0, pl.y - 1.0, right.x, std);
    aWY += sgsr1WeightY(pl.x - 2.0, pl.y - 1.0, right.y, std);
    aWY += sgsr1WeightY(pl.x - 2.0, pl.y, right.z, std);
    aWY += sgsr1WeightY(pl.x - 1.0, pl.y, right.w, std);
    if (!(abs(aWY.x) > 1.0e-6)) return color;

    float finalY = aWY.y / aWY.x;
    float maxY = max(max(left.y, left.z), max(right.x, right.w));
    float minY = min(min(left.y, left.z), min(right.x, right.w));
    finalY = clamp((1.0 + 2.0 * sharpness) * finalY, minY, maxY);

    float deltaY = clamp(finalY - centeredGreen, -23.0 / 255.0, 23.0 / 255.0);
    color.rgb = clamp(color.rgb + vec3(deltaY), vec3(0.0), vec3(1.0));
    return color;
}

#endif // WINLATOR_SGSR1_GLSL
