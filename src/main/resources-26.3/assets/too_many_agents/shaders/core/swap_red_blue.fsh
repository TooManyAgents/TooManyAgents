#version 330
#extension GL_ARB_separate_shader_objects : require

// Chromium's BGRA bytes, read as RGBA, put back in order.
uniform sampler2D InSampler;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

void main() {
    fragColor = texture(InSampler, texCoord).bgra;
}
