package dev.expertpvp.replay.p0;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Small independently authored cuboid mesh adapter. Vertices are immutable after build. */
final class ReplayMeshBuilder {
    static final int STRIDE=20,MAX_BYTES=256*1024;
    private record Face(float[] positions,float nx,float ny,float nz,int color,float cx,float cy,float cz){}
    record Mesh(ByteBuffer vertices,int vertexCount){long bytes(){return vertices.remaining();}}
    private final List<Face> faces=new ArrayList<>();
    private static final int[][] SIDES={{0,4,6,2},{1,3,7,5},{0,1,5,4},{2,6,7,3},{0,2,3,1},{4,5,7,6}};
    private static final float[][] NORMALS={{-1,0,0},{1,0,0},{0,-1,0},{0,1,0},{0,0,-1},{0,0,1}};
    ReplayMeshBuilder box(Matrix4f transform,float x0,float y0,float z0,float x1,float y1,float z1,int color){
        float[][] corners=new float[8][3];
        for(int i=0;i<8;i++){
            Vector3f v=transform.transformPosition((i&1)==0?x0:x1,(i&2)==0?y0:y1,(i&4)==0?z0:z1,new Vector3f());
            corners[i]=new float[]{v.x,v.y,v.z};
        }
        for(int side=0;side<6;side++){
            float[] p=new float[12];float cx=0,cy=0,cz=0;
            for(int i=0;i<4;i++){
                float[] v=corners[SIDES[side][i]];System.arraycopy(v,0,p,i*3,3);cx+=v[0];cy+=v[1];cz+=v[2];
            }
            float[] n=NORMALS[side];Vector3f normal=transform.transformDirection(n[0],n[1],n[2],new Vector3f()).normalize();
            faces.add(new Face(p,normal.x,normal.y,normal.z,color,cx/4,cy/4,cz/4));
        }
        if(faces.size()*6*STRIDE>MAX_BYTES)throw new IllegalStateException("Replay mesh upload cap");
        return this;
    }
    ReplayMeshBuilder box(float x,float y,float z,float w,float h,float d,int color){return box(new Matrix4f(),x,y,z,x+w,y+h,z+d,color);}
    Mesh build(ReplayCamera.Snapshot sortFrom,ByteBuffer staging){
        if(sortFrom!=null)faces.sort(Comparator.comparingDouble((Face f)->{
            double x=f.cx-sortFrom.x(),y=f.cy-sortFrom.y(),z=f.cz-sortFrom.z();return -(x*x+y*y+z*z);
        }));
        int bytes=faces.size()*6*STRIDE;
        if(bytes>staging.capacity())throw new IllegalStateException("Replay staging cap");
        ByteBuffer b=staging.duplicate().clear().limit(bytes).slice().order(ByteOrder.nativeOrder());
        for(Face f:faces)for(int i:new int[]{0,1,2,2,3,0}){
            b.putFloat(f.positions[i*3]).putFloat(f.positions[i*3+1]).putFloat(f.positions[i*3+2]);
            b.put((byte)(f.color>>16)).put((byte)(f.color>>8)).put((byte)f.color).put((byte)(f.color>>>24));
            b.put((byte)(f.nx*127)).put((byte)(f.ny*127)).put((byte)(f.nz*127)).put((byte)0);
        }
        b.flip();return new Mesh(b,b.remaining()/STRIDE);
    }
    static ReplayMeshBuilder section(){
        ReplayMeshBuilder b=new ReplayMeshBuilder();
        // One section, x/z -6..5. Top tiles and the section rim are explicit fixture geometry.
        for(int x=-6;x<6;x++)for(int z=-6;z<6;z++)b.box(x,-.28f,z,1,.28f,1,
            ((x+z)&1)==0?0xFF526572:0xFF465866);
        // Stairs, slab, fence and two contrasting depth landmarks.
        for(int i=0;i<3;i++){
            b.box(-4+i*.7f,0,-3,.7f,(i+1)*.38f,1.5f,0xFFB2ACA1);
            b.box(-4+i*.7f,(i+1)*.38f,-3,.7f,.025f,1.5f,0xFFD5CDB9);
        }
        b.box(3,0,1.5f,1,.5f,1,0xFFB19A78);
        for(int i=0;i<3;i++){
            b.box(2.8f+i*.7f,0,-3,.15f,1.15f,.15f,0xFF9C7048);
            if(i<2){b.box(2.9f+i*.7f,.4f,-2.97f,.6f,.12f,.09f,0xFFC0955A);b.box(2.9f+i*.7f,.83f,-2.97f,.6f,.12f,.09f,0xFFC0955A);}
        }
        b.box(-3.9f,0,2.7f,.8f,1.1f,.8f,0xFF7565A6);
        b.box(-3.85f,1.1f,2.75f,.7f,.35f,.7f,0xFFFFD780);
        b.box(.1f,0,-3.1f,.9f,1.65f,.9f,0xFF485363);
        b.box(.2f,1.65f,-3,.7f,.08f,.7f,0xFF76CAE0);
        // The fluid basin has an opaque floor so alpha/depth can be inspected.
        b.box(2.8f,-.03f,2.9f,2.2f,.08f,1.8f,0xFF427187);
        // The nearer red box is submitted before the green one. Preset 3 tests real depth rejection.
        b.box(-4.45f,.55f,.55f,.9f,.9f,.9f,0xFFFF344C);
        b.box(-4.9f,.1f,-1.9f,1.8f,1.8f,1.8f,0xFF2BE58B);
        return b;
    }
    static ReplayMeshBuilder translucent(){
        ReplayMeshBuilder b=new ReplayMeshBuilder();
        b.box(-.7f,.03f,1.7f,1.3f,1.8f,.12f,0x507EDAF1);
        b.box(2.85f,.06f,2.95f,2.1f,.16f,1.7f,0xA044BBDC);
        return b;
    }
    static ReplayMeshBuilder actors(SyntheticReplayScene.Snapshot scene){
        ReplayMeshBuilder b=new ReplayMeshBuilder();
        for(var p:scene.players())player(b,p);
        var a=scene.projectile();Matrix4f arrow=new Matrix4f().translate(a.x(),a.y(),a.z())
            .rotateY((float)Math.toRadians(a.yaw())).rotateX((float)Math.toRadians(a.pitch()));
        b.box(arrow,-.025f,-.025f,-.48f,.025f,.025f,.48f,0xFFC9AF72);
        b.box(arrow,-.075f,-.075f,.35f,.075f,.075f,.55f,0xFFDAE2EA);
        b.box(arrow,-.13f,-.018f,-.47f,.13f,.018f,-.25f,0xFFF5E9D0);
        b.box(arrow,-.018f,-.13f,-.47f,.018f,.13f,-.25f,0xFFF5E9D0);
        return b;
    }
    private static void player(ReplayMeshBuilder b,SyntheticReplayScene.PlayerPose p){
        boolean crouch=p.pose()==SyntheticReplayScene.Pose.CROUCHING;
        float drop=crouch?-.17f:0;
        Matrix4f root=new Matrix4f().translate(p.x(),p.y(),p.z()).rotateY((float)Math.toRadians(p.bodyYaw()));
        Matrix4f torso=new Matrix4f(root).translate(0,1.05f+drop,0).rotateX(crouch?.25f:0);
        b.box(torso,-.25f,-.34f,-.13f,.25f,.34f,.13f,p.shirt());
        Matrix4f head=new Matrix4f().translate(p.x(),p.y()+1.62f+drop,p.z())
            .rotateY((float)Math.toRadians(p.headYaw())).rotateX((float)Math.toRadians(p.headPitch()));
        b.box(head,-.25f,-.25f,-.25f,.25f,.25f,.25f,0xFFDCA981);
        b.box(head,-.255f,.12f,-.255f,.255f,.265f,.255f,0xFF453E3D);
        // Eyes and nose visibly identify the head direction independently of the torso.
        b.box(head,-.16f,-.01f,.252f,-.06f,.075f,.27f,0xFF132A37);
        b.box(head,.06f,-.01f,.252f,.16f,.075f,.27f,0xFF132A37);
        b.box(head,-.045f,-.09f,.25f,.045f,0,.31f,0xFFB57960);
        if(p.helmet()){
            b.box(head,-.285f,.1f,-.285f,.285f,.3f,.285f,0xFF77CDD6);
            b.box(head,-.285f,-.15f,-.285f,-.23f,.15f,.28f,0xFF4C9CAD);
            b.box(head,.23f,-.15f,-.285f,.285f,.15f,.28f,0xFF4C9CAD);
        }
        limb(b,root,-.35f,1.28f+drop,p.rightArm(),p.shirt(),false);
        limb(b,root,.35f,1.28f+drop,p.leftArm(),p.shirt(),false);
        limb(b,root,-.135f,.71f+drop,p.rightLeg(),p.trousers(),true);
        limb(b,root,.135f,.71f+drop,p.leftLeg(),p.trousers(),true);
        if(p.sword()){
            Matrix4f hand=new Matrix4f(root).translate(-.35f,1.28f+drop,0).rotateX(p.rightArm()).translate(0,-.62f,0).rotateX(-1.2f);
            b.box(hand,-.035f,-.13f,-.035f,.035f,.05f,.035f,0xFFB89454);
            b.box(hand,-.14f,.05f,-.045f,.14f,.1f,.045f,0xFF788C93);
            b.box(hand,-.055f,.1f,-.025f,.055f,.76f,.025f,0xFF8DEAF1);
        }
        if(p.shield()){
            Matrix4f shield=new Matrix4f(root).translate(.38f,.93f+drop,.27f).rotateY(-.35f);
            b.box(shield,-.31f,-.4f,-.06f,.31f,.4f,.06f,0xFF74553E);
            b.box(shield,-.055f,-.38f,.062f,.055f,.38f,.075f,0xFFB9C5C9);
            b.box(shield,-.3f,-.05f,.062f,.3f,.05f,.075f,0xFFB9C5C9);
        }
    }
    private static void limb(ReplayMeshBuilder b,Matrix4f root,float x,float y,float angle,int color,boolean leg){
        Matrix4f m=new Matrix4f(root).translate(x,y,0).rotateX(angle);
        b.box(m,-.115f,-.65f,-.115f,.115f,0,.115f,color);
        b.box(m,-.118f,-.67f,-.118f,.118f,-.5f,leg?.19f:.118f,leg?0xFF242F3C:0xFFDCA981);
    }
}
