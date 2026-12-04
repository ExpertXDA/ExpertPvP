package dev.expertpvp.replay.p0;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** Fixed scene for testing replay camera movement, depth and animation. */
public final class SyntheticReplayScene {
    public enum Pose {STANDING,CROUCHING}
    public record PlayerPose(int id,float x,float y,float z,float bodyYaw,float headYaw,float headPitch,
                             Pose pose,float rightArm,float leftArm,float rightLeg,float leftLeg,
                             int shirt,int trousers,boolean helmet,boolean sword,boolean shield){}
    public record ProjectilePose(float x,float y,float z,float yaw,float pitch){}
    public record Snapshot(long timeUs,List<PlayerPose> players,ProjectilePose projectile){
        public Snapshot{players=List.copyOf(players);}
        public String canonicalHash(){
            try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(toString().getBytes(StandardCharsets.UTF_8)));}
            catch(NoSuchAlgorithmException ex){throw new AssertionError(ex);}
        }
    }
    public static final List<String> FIDELITY=List.of("SYNTHETIC_FIXTURE","OWN_CUBOID_PLAYER_ADAPTER",
        "OWN_BLOCK_GEOMETRY","FLAT_MATERIALS_NO_SKIN_OR_ITEM_TEXTURES","APPROXIMATE_FLUID_NO_VANILLA_ANIMATION",
        "OWN_DIRECTIONAL_AND_POINT_LIGHT");
    private SyntheticReplayScene(){}
    public static Snapshot at(long timeUs){
        long t=Math.clamp(timeUs,0,ReplayClock.DURATION_US);
        float phase=(float)(t/1_000_000.0*Math.PI*1.3),walk=(float)Math.sin(phase)*.32f;
        return new Snapshot(t,List.of(
            new PlayerPose(1,-1.35f,0,.1f,-28,24,-8,Pose.STANDING,-.95f-walk*.3f,.18f,walk,-walk,
                0xFF298DB2,0xFF303E63,true,true,false),
            new PlayerPose(2,1.35f,0,-.65f,138,182,12,Pose.CROUCHING,-.4f,-1.1f,.48f,-.18f,
                0xFFD77945,0xFF4D384A,false,false,true)),
            new ProjectilePose(-1.8f+(float)(t%4_000_000L)/4_000_000f*3.8f,1.65f,-.15f,90,-9));
    }
}
