#version 330
layout(std140) uniform ReplayView {
    mat4 ViewProjection;
    vec4 ReplayLight;
    vec4 ReplayCamera;
};
in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV2;
in vec3 Normal;
out vec4 vertexColor;
out vec2 textureUv;
out vec3 worldPosition;
out vec3 worldNormal;
out vec2 recordedLight;
void main() {
    gl_Position=ViewProjection*vec4(Position,1.0);
    vertexColor=Color;
    textureUv=UV0;
    worldPosition=Position;
    worldNormal=Normal;
    recordedLight=clamp(vec2(UV2)/240.0,0.0,1.0);
}
