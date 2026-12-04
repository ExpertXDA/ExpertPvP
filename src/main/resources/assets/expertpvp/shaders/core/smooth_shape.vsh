#version 330
#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>
in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;
out vec2 point;
out vec4 tint;
flat out vec2 size;
flat out float radius;
void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    point = UV0;
    tint = Color;
    size = vec2(UV2);
    radius = float(UV1.x);
}
