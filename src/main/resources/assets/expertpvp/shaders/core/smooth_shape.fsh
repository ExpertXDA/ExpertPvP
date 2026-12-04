#version 330
in vec2 point;
in vec4 tint;
flat in vec2 size;
flat in float radius;
out vec4 fragColor;
void main() {
    vec2 q = abs(point - size * 0.5) - (size * 0.5 - radius);
    float distance = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
    float aa = max(fwidth(distance), 0.001);
    float coverage = 1.0 - smoothstep(-aa * 0.5, aa * 0.5, distance);
    fragColor = vec4(tint.rgb, tint.a * coverage);
}
