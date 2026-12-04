#version 330

layout(std140) uniform ReplayView {
    mat4 ViewProjection;
    vec4 ReplayLight;
    vec4 ReplayCamera;
};

in vec3 Position;
in vec4 Color;
in vec3 Normal;
out vec4 vertexColor;
out vec3 worldPosition;
out vec3 worldNormal;

void main() {
    gl_Position = ViewProjection * vec4(Position, 1.0);
    vertexColor = Color;
    worldPosition = Position;
    worldNormal = Normal;
}
