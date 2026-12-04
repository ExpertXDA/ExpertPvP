#version 330

layout(std140) uniform ReplayView {
    mat4 ViewProjection;
    vec4 ReplayLight;
    vec4 ReplayCamera;
};

in vec4 vertexColor;
in vec3 worldPosition;
in vec3 worldNormal;
out vec4 fragColor;

void main() {
    vec3 normal = normalize(worldNormal);
    vec3 sunDirection = normalize(vec3(-0.45, 0.85, 0.35));
    float sun = max(dot(normal, sunDirection), 0.0);
    vec3 lampDelta = ReplayLight.xyz - worldPosition;
    float lamp = max(dot(normal, normalize(lampDelta)), 0.0) / (1.0 + dot(lampDelta, lampDelta) * 0.24);
    vec3 lit = vertexColor.rgb * (vec3(0.36, 0.40, 0.46) + sun * vec3(0.62, 0.60, 0.55) + lamp * vec3(0.62, 0.34, 0.12));
    float fog = smoothstep(20.0, 42.0, distance(ReplayCamera.xyz, worldPosition));
    fragColor = vec4(mix(lit, vec3(0.075, 0.137, 0.212), fog), vertexColor.a);
}
