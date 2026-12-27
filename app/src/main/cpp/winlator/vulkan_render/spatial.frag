#version 450
#extension GL_GOOGLE_include_directive : require
#include "spatial_pc.glsl"
layout(binding=0) uniform sampler2D src;
layout(location=0) in vec2 uv;
layout(location=0) out vec4 result;

vec3 tap(vec2 offset) { return textureLod(src, uv + offset / pc.sourceSize, 0.0).rgb; }

// EASU intermediate is in framebuffer coordinates. Clamp to the window,
// including letterbox boundaries. Standalone RCAS samples the source directly.
vec3 sampleCross(ivec2 delta) {
    if (pc.mode != 3) return tap(vec2(delta));
    ivec2 size = textureSize(src,0);
    ivec4 edges = ivec4(ceil((pc.ndc * 0.5 + 0.5) * vec4(size,size) - 0.5));
    ivec2 p = clamp(ivec2(gl_FragCoord.xy)+delta, max(edges.xy,ivec2(0)), min(edges.zw,size)-1);
    return texelFetch(src,p,0).rgb;
}

// FidelityFX FSR 1.0 RCAS, AMD (MIT). One shared lobe for all channels.
vec3 rcas(vec3 c) {
    vec3 n=sampleCross(ivec2(0,-1)), s=sampleCross(ivec2(0,1));
    vec3 w=sampleCross(ivec2(-1,0)), e=sampleCross(ivec2(1,0));
    vec3 lo=min(min(n,s),min(w,e)), hi=max(max(n,s),max(w,e));
    vec3 hitMin=min(lo,c)/max(4.0*hi,vec3(1e-6));
    vec3 hitMax=(1.0-max(hi,c))/max(4.0-4.0*lo,vec3(1e-6));
    vec3 limit=-min(hitMin,hitMax);
    float lobe=clamp(max(limit.r,max(limit.g,limit.b)),-0.1875,0.0)*pc.sharpness;
    return (c+lobe*(n+s+w+e))/(1.0+4.0*lobe);
}

// CAS cross kernel: limit gain near black and white to avoid clipping.
vec3 cas(vec3 c) {
    vec3 n=tap(vec2(0,-1)), s=tap(vec2(0,1)), e=tap(vec2(1,0)), w=tap(vec2(-1,0));
    vec3 lo=min(c,min(min(n,s),min(e,w)));
    vec3 hi=max(c,max(max(n,s),max(e,w)));
    vec3 amp=sqrt(clamp(min(lo,1.0-hi)/max(hi,vec3(1e-5)),0.0,1.0));
    vec3 weight=-amp/mix(8.0,5.0,pc.sharpness);
    return (c+weight*(n+s+e+w))/(1.0+4.0*weight);
}

void main() {
    vec3 color=sampleCross(ivec2(0));
    color = pc.mode == 6 ? cas(color) : rcas(color);
    result=vec4(clamp(color,0.0,1.0),1);
}
