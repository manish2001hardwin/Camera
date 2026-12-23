#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
precision highp sampler3D;

uniform samplerExternalOES uFrame;
uniform sampler3D uLut;
uniform float uLutSize;
uniform float uIntensity;

in vec2 vUv;
out vec4 fragColor;

void main() {
    vec3 source = clamp(texture(uFrame, vUv).rgb, 0.0, 1.0);
    // Map 0..1 onto texel centres, matching the CPU trilinear lookup.
    vec3 coord = source * ((uLutSize - 1.0) / uLutSize) + 0.5 / uLutSize;
    vec3 graded = texture(uLut, coord).rgb;
    fragColor = vec4(mix(source, graded, uIntensity), 1.0);
}
