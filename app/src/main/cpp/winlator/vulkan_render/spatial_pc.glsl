// Matches WindowPushConstants. Only full, opaque source windows use these pipelines.
layout(push_constant) uniform PC {
    vec4 ndc;
    int useTexAlpha;
    int mode;
    vec2 sourceSize;
    vec2 backingSize;
    vec2 outputSize;
    float sharpness;
} pc;
