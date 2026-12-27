# Snapdragon Game Super Resolution 1

`sgsr1.glsl` adapts Qualcomm's official SGSR1 mobile spatial upscaler. It is
SGSR1, not the newer SGSR2 temporal algorithm. Its 12-tap Lanczos-like filter,
green-channel edge detection, adaptive weights and sharpening come from upstream.

## Pinned upstream and license

- Canonical repository: <https://github.com/SnapdragonGameStudios/snapdragon-gsr>.
  Former `quic` / `SnapdragonStudios` repository URLs redirect to this repository.
- Commit: `d926f074bcb9d714e179f1ce0fcb9ee2eeb5074e` (2025-10-16).
- Source: <https://github.com/SnapdragonGameStudios/snapdragon-gsr/blob/d926f074bcb9d714e179f1ce0fcb9ee2eeb5074e/sgsr/v1/include/glsl/sgsr1_shader_mobile.frag>.
- Source Git blob SHA-1: `7074999ee7cba4989fb807b805c104620166e991`.
- Source SHA-256 (unmodified raw bytes):
  `93e8db987dc79f62e68805f968d63989e5d50daebe4d040e4c7104047ad49139`.
- License: BSD-3-Clause. `LICENSE` reproduces the complete upstream license:
  <https://github.com/SnapdragonGameStudios/snapdragon-gsr/blob/d926f074bcb9d714e179f1ce0fcb9ee2eeb5074e/LICENSE>.
- License SHA-256 (unmodified raw bytes):
  `bc496633d3db8c6ca1362216ec382d361b69c7d5518acd6bbfd91503febfb3ef`.

The shader's original notice is retained verbatim:

```text
Copyright (c) 2025, Qualcomm Innovation Center, Inc. All rights reserved.
SPDX-License-Identifier: BSD-3-Clause
```

The upstream repository license carries its separate 2023 copyright notice;
both notices are retained. Binary redistribution must include the copyright
notices, complete license conditions and disclaimer in its accompanying
documentation or materials. No Qualcomm endorsement is implied.
The application includes these notices, pinned source information and the full
license in `app/src/main/assets/licenses/snapdragon-gsr.txt` for APK distribution.

## Function contract

```glsl
vec4 sgsr1Upscale(sampler2D source, vec2 uv, vec2 sourceSize, float sharpness);
```

- Input is a finite, normalized SDR RGBA image. Use a normalized-coordinate
  sampler with linear filtering, mip level 0 accessible and anisotropy disabled.
- `sourceSize` is the integer width/height of valid content starting at texel
  `(0,0)`, with each dimension at least 1 and no larger than the bound view's
  `textureSize(source, 0)`. The helper defensively floors/clamps these dimensions.
- `uv` is normalized to that content rectangle, not to a larger backing image.
  Finite coordinates outside the content are clamped to its first/last centers.
- Physical backing size is queried with `textureSize(source, 0)`. Right/bottom
  padding is never sampled; a cropped region with a nonzero origin needs a
  separate contract and is not supported by this three-argument function.
- Returns upscaled RGB with the base filtered source alpha unchanged, including
  zero and fractional alpha. It does not synthesize alpha or force opacity.
  The helper does not convert between straight and premultiplied alpha.
- The caller enables it only for upscaling and keeps the cursor on its ordinary
  sampling path. Lowering the game's render resolution is the caller/user's job.

Include from Vulkan GLSL after the caller's version and include-extension lines:

```glsl
#version 450
#extension GL_GOOGLE_include_directive : require
#include "sgsr1.glsl"
```

Pass `-I<path-to-this-directory>` to glslang. The include has an include guard,
prefixed helper names, and no version, extension, uniform or entry-point
declarations. It uses only ordinary float32 arithmetic and core texture operations.

## Adaptation differences

1. Removed the standalone GLES entry point, precision declarations, interface
   variables, uniforms and unused configuration branches. The function uses the
   official default `OperationMode = 1` (green), edge threshold `8/255` and edge
   sharpness `2.0` at the default slider position (0.5). Edge direction is a separate HQ shader.
2. Kept the upstream 12 sample positions, `fastLanczos2`, `weightY`, mean/contrast
   normalization, neighborhood min/max limits and the `23/255` high-contrast correction limit.
   This is an upsampling filter, not a replacement sharpening-only pass.
3. Converted content-normalized UV to backing UV and clamped the base sample to
   valid texel centers. Hardware gathers run only if their whole 2x2 footprint is
   valid; edge gathers use individually clamped level-0 `texelFetch` operations
   in the same component order. Sampler wrapping cannot reach invalid texels.
4. Preserved the base sample's alpha. The upstream alpha scratch variable is a
   separate `centeredGreen` local here; the final upstream `alpha = 1` is removed.
5. Added `1e-6` denominator guards for contrast and accumulated filter weight;
   degenerate neighborhoods return the base sample instead of dividing by zero.

Away from the content boundary the normal cost is one filtered color sample
and one green gather; detected edges add three gathers and twelve filter taps.
Clamped texel-fetch fallbacks are restricted to boundary footprints. Actual GPU
cost and image quality require device testing.
