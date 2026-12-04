#version 330
uniform sampler2D Sampler0;
in vec2 localUV;
in vec4 tint;
in vec2 screenUV;
flat in vec2 panelSize;
flat in vec2 optics;
flat in float shadowEnabled;
out vec4 fragColor;

float roundedBox(vec2 p, vec2 halfSize, float radius) {
    vec2 q = abs(p) - halfSize + radius;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
}
vec3 scatter(vec2 uv, vec2 radius) {
    vec3 c = texture(Sampler0, uv).rgb * 4.0;
    c += texture(Sampler0, uv + vec2(radius.x, 0.0)).rgb * 2.0;
    c += texture(Sampler0, uv - vec2(radius.x, 0.0)).rgb * 2.0;
    c += texture(Sampler0, uv + vec2(0.0, radius.y)).rgb * 2.0;
    c += texture(Sampler0, uv - vec2(0.0, radius.y)).rgb * 2.0;
    c += texture(Sampler0, uv + radius).rgb;
    c += texture(Sampler0, uv - radius).rgb;
    c += texture(Sampler0, uv + vec2(radius.x, -radius.y)).rgb;
    c += texture(Sampler0, uv + vec2(-radius.x, radius.y)).rgb;
    return c / 16.0;
}
void main() {
    vec2 p = (localUV - 0.5) * panelSize;
    vec2 halfSize = panelSize * 0.5;
    float radius = clamp(min(panelSize.x, panelSize.y) * 0.28, 7.0, 14.0);
    float d = roundedBox(p, halfSize, radius);
    float aa = max(fwidth(d), 0.25);
    float mask = 1.0 - smoothstep(-aa, aa, d);
    float shadowD = roundedBox(p - vec2(0.0, 2.5), halfSize, radius);
    float shadow = exp(-max(shadowD, 0.0) * 0.48) * 0.19 * (1.0 - mask) * shadowEnabled;
    if (mask < 0.001) {
        fragColor = vec4(0.005, 0.008, 0.018, shadow * tint.a);
        return;
    }
    vec2 q = abs(p) - halfSize + radius;
    vec2 normal = q.x > 0.0 && q.y > 0.0 ? normalize(max(q, 0.0)) * sign(p)
        : (q.x > q.y ? vec2(sign(p.x), 0.0) : vec2(0.0, sign(p.y)));
    float bevel = pow(clamp(1.0 + d / 7.0, 0.0, 1.0), 2.0);
    float guiScale = 1.0 / max(length(vec2(dFdx(p.x), dFdy(p.x))), 0.1);
    vec2 pixelUV = vec2(length(vec2(dFdx(screenUV.x), dFdy(screenUV.x))), length(vec2(dFdx(screenUV.y), dFdy(screenUV.y))));
    vec2 nScreen = vec2(normal.x, -normal.y);
    vec2 bend = nScreen * bevel * (3.0 + optics.y * 4.0) * guiScale * pixelUV;
    vec2 sampleUV = clamp(screenUV + bend, vec2(0.002), vec2(0.998));
    vec3 scene = scatter(sampleUV, 3.6 * guiScale * pixelUV);
    float luminance = dot(scene, vec3(0.2126, 0.7152, 0.0722));
    float dim = mix(0.78, 0.49, smoothstep(0.05, 0.85, luminance));
    vec3 glassTint = mix(vec3(0.018, 0.025, 0.045), tint.rgb, 0.055);
    vec3 color = mix(scene * dim, glassTint, 0.20);
    // Geometry-driven caustic edge and restrained moving specular light.
    vec2 lightDir = normalize(vec2(-0.45 + sin(optics.x) * 0.14 * optics.y, -0.9));
    float light = max(dot(normal, lightDir), 0.0);
    float rim = exp(-pow(d + 0.65, 2.0) * 1.4);
    float inner = exp(-pow(d + 2.0, 2.0) * 0.45);
    vec3 edgeTint = mix(vec3(0.43, 0.82, 1.0), vec3(0.94, 0.60, 0.91), localUV.x);
    float edgeSweep = pow(max(0.0, cos(atan(normal.y, normal.x) - optics.x)), 18.0);
    vec3 cyanRim = mix(vec3(0.22, 0.72, 1.0), vec3(0.70, 0.92, 1.0), light * 0.55);
    color += cyanRim * rim * (0.095 + light * 0.27 + edgeSweep * 0.18 * optics.y);
    color += edgeTint * bevel * (0.018 + light * 0.075) * optics.y;
    color += vec3(0.9, 0.96, 1.0) * inner * light * 0.055;
    float sheen = pow(max(0.0, 1.0 - length((localUV - vec2(0.22, -0.25)) * vec2(1.0, 0.8))), 3.0);
    color += sheen * 0.08;
    fragColor = vec4(color, mask * tint.a);
}
