#version 450
#extension GL_GOOGLE_include_directive : require
#include "sgsr/sgsr1.glsl"

layout(binding = 0) uniform sampler2D texSampler;
layout(push_constant) uniform PC {
    float ndcX0;
    float ndcY0;
    float ndcX1;
    float ndcY1;
    int   useTexAlpha;
    int   spatialUpscaler;
    float sourceWidth;
    float sourceHeight;
    float backingWidth;
    float backingHeight;
    float outputWidth;
    float outputHeight;
    float sharpness;
} pc;
layout(location = 0) in vec2 fragTexCoord;
layout(location = 0) out vec4 outColor;
void main() {
    vec4 c;
    // Only original source-window draws enable SGSR. Cursor and FG output
    // keep the ordinary sample. Local UV describes the logical content rect;
    // the helper obtains the allocation extent from textureSize(), not stride.
    vec2 sourceSize=vec2(pc.sourceWidth,pc.sourceHeight);
    vec2 backingSize=vec2(pc.backingWidth,pc.backingHeight);
    if (pc.spatialUpscaler==1 && pc.useTexAlpha==0 &&
        all(greaterThanEqual(sourceSize,vec2(2.0))) &&
        all(lessThanEqual(sourceSize,backingSize)) &&
        all(equal(backingSize,vec2(textureSize(texSampler,0))))) {
        c=sgsr1Upscale(texSampler,fragTexCoord,sourceSize,pc.sharpness);
    } else {
        c=texture(texSampler,fragTexCoord);
    }
    outColor = vec4(c.rgb, pc.useTexAlpha != 0 ? c.a : 1.0);
}
