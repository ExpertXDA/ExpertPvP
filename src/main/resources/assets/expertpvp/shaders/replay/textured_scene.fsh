#version 330
layout(std140) uniform ReplayView {
    mat4 ViewProjection;
    vec4 ReplayLight;
    vec4 ReplayCamera;
};
uniform sampler2D ReplayTexture;
#ifdef REPLAY_GLINT
uniform sampler2D ReplayFoil;
#endif
in vec4 vertexColor;
in vec2 textureUv;
in vec3 worldPosition;
in vec3 worldNormal;
in vec2 recordedLight;
out vec4 fragColor;
void main() {
    vec4 color=texture(ReplayTexture,textureUv)*vertexColor;
#ifdef REPLAY_CUTOUT
    if(color.a<0.1)discard;
#endif
    if(color.a<0.004)discard;
    vec3 normal=normalize(worldNormal+vec3(0.000001));
    float shade=0.6+0.4*max(dot(normal,normalize(vec3(-0.3,0.85,0.4))),0.0);
    float light=max(recordedLight.x,recordedLight.y);
    vec3 lit=color.rgb*(0.16+0.84*light)*shade;
#ifdef REPLAY_GLINT
    // Work in texels so a 16px item sprite and a standalone armor texture have comparable sheen.
    vec2 foilUv=mat2(0.866,-0.5,0.5,0.866)*(textureUv*vec2(textureSize(ReplayTexture,0))/48.0);
    foilUv+=ReplayLight.w*vec2(-8.0,13.0)/120.0;
    vec4 foil=texture(ReplayFoil,foilUv);
    float sheen=smoothstep(0.21,0.80,foil.b)*foil.a;
    lit+=(1.0-lit)*vec3(0.63,0.34,1.0)*(0.5*sheen);
#endif
    float fog=smoothstep(64.0,128.0,distance(ReplayCamera.xyz,worldPosition));
    fragColor=vec4(mix(lit,vec3(0.075,0.137,0.212),fog),color.a);
}
