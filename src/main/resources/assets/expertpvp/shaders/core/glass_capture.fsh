#version 330
uniform sampler2D Sampler0;
in vec2 uv;
out vec4 fragColor;
void main() {
    vec2 pixel = 1.25 / vec2(textureSize(Sampler0, 0));
    vec3 c = texture(Sampler0, uv + pixel).rgb;
    c += texture(Sampler0, uv - pixel).rgb;
    c += texture(Sampler0, uv + vec2(pixel.x, -pixel.y)).rgb;
    c += texture(Sampler0, uv + vec2(-pixel.x, pixel.y)).rgb;
    fragColor = vec4(c * 0.25, 1.0);
}
