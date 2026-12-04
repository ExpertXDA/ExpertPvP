package dev.expertpvp.replay.p0;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/** Owned fly-camera DTO; it deliberately has no Entity, Level or Minecraft reference. */
public final class ReplayCamera {
    public record Snapshot(float x,float y,float z,float yaw,float pitch,float fov){}
    private float x,y,z,yaw,pitch,fov=58;
    private final float horizontalLimit,minimumY,maximumY,farPlane;
    public ReplayCamera(){this(32,.15f,24,128);}
    public ReplayCamera(float horizontalLimit,float minimumY,float maximumY,float farPlane){
        if(!Float.isFinite(horizontalLimit)||horizontalLimit<1||horizontalLimit>4096||!Float.isFinite(minimumY)||!Float.isFinite(maximumY)||minimumY>=maximumY||!Float.isFinite(farPlane)||farPlane<64||farPlane>4096)throw new IllegalArgumentException("Replay camera limits");
        this.horizontalLimit=horizontalLimit;this.minimumY=minimumY;this.maximumY=maximumY;this.farPlane=farPlane;preset(0);
    }
    public void pose(float x,float y,float z,float yaw,float pitch,float fov){
        for(float value:new float[]{x,y,z,yaw,pitch,fov})if(!Float.isFinite(value))throw new IllegalArgumentException("Replay camera finite pose");
        this.x=Math.clamp(x,-horizontalLimit,horizontalLimit);this.y=Math.clamp(y,minimumY,maximumY);this.z=Math.clamp(z,-horizontalLimit,horizontalLimit);
        this.yaw=((yaw+180)%360+360)%360-180;this.pitch=Math.clamp(pitch,-89.9f,89.9f);this.fov=Math.clamp(fov,30,110);
    }
    public Snapshot snapshot(){return new Snapshot(x,y,z,yaw,pitch,fov);}
    public void preset(int index){
        switch(Math.floorMod(index,4)){
            case 3 -> lookAt(-4,1,8,-4,1,0);
            case 1 -> lookAt(4.8f,3.6f,6.4f,0,1.1f,0);
            case 2 -> lookAt(-5.4f,2.6f,-5.8f,0,1.1f,0);
            default -> lookAt(7.8f,6.5f,10.5f,0,.65f,0);
        }
    }
    private void lookAt(float px,float py,float pz,float tx,float ty,float tz){
        x=px;y=py;z=pz;
        yaw=(float)Math.toDegrees(Math.atan2(tx-px,tz-pz));
        pitch=(float)Math.toDegrees(Math.atan2(ty-py,Math.hypot(tx-px,tz-pz)));
    }
    public void rotate(double dx,double dy){
        yaw+=(float)dx*.28f;pitch=Math.clamp(pitch-(float)dy*.28f,-85,85);
        yaw=((yaw+180)%360+360)%360-180;
    }
    public void move(float forward,float strafe,float vertical,float distance){
        float r=(float)Math.toRadians(yaw),s=(float)Math.sin(r),c=(float)Math.cos(r);
        x+=distance*(forward*s-strafe*c);z+=distance*(forward*c+strafe*s);y+=vertical*distance;
        x=Math.clamp(x,-horizontalLimit,horizontalLimit);y=Math.clamp(y,minimumY,maximumY);z=Math.clamp(z,-horizontalLimit,horizontalLimit);
    }
    public void zoom(double scroll){fov=Math.clamp(fov-(float)scroll*3,30,90);}
    public Matrix4f viewProjection(float aspect){
        float yr=(float)Math.toRadians(yaw),pr=(float)Math.toRadians(pitch),cp=(float)Math.cos(pr);
        Vector3f at=new Vector3f(x+(float)Math.sin(yr)*cp,y+(float)Math.sin(pr),z+(float)Math.cos(yr)*cp);
        return new Matrix4f().perspective((float)Math.toRadians(fov),aspect,.08f,farPlane)
            .lookAt(new Vector3f(x,y,z),at,new Vector3f(0,1,0));
    }
}
