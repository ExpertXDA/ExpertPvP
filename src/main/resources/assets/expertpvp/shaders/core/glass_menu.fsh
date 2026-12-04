#version 330
in vec2 uv;
out vec4 fragColor;
void main() {
    // A deliberate ambient scene when there is no world. Never feed last frame's UI back into glass.
    vec3 c = vec3(0.018, 0.027, 0.052);
    c += vec3(0.035, 0.24, 0.36) * exp(-length((uv - vec2(0.14, 0.76)) * vec2(2.4, 2.0)) * 2.0);
    c += vec3(0.22, 0.07, 0.30) * exp(-length((uv - vec2(0.83, 0.18)) * vec2(2.0, 2.6)) * 2.2);
    c += vec3(0.05, 0.09, 0.18) * exp(-pow((uv.y - (0.65 - uv.x * 0.35)) * 5.0, 2.0));
    fragColor = vec4(c, 1.0);
}
