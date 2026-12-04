#version 330
#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;

out vec2 localUV;
out vec4 tint;
out vec2 screenUV;
flat out vec2 panelSize;
flat out vec2 optics;
flat out float shadowEnabled;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    screenUV = gl_Position.xy / gl_Position.w * 0.5 + 0.5;
    localUV = UV0;
    tint = Color;
    panelSize = vec2(UV2);
    optics = vec2(float(UV1.x) / 32767.0 * 6.2831853, float(UV1.y % 2000) / 1000.0);
    shadowEnabled = UV1.y >= 2000 ? 1.0 : 0.0;
}
