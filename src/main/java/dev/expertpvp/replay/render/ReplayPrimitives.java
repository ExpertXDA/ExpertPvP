package dev.expertpvp.replay.render;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/** Small explicit textured fallback shapes; never substituted for supported baked/common models. */
final class ReplayPrimitives {
    private ReplayPrimitives(){}
    static void box(ReplayMeshWriter output,ReplayMaterial material,Matrix4f transform,float x0,float y0,float z0,float x1,float y1,float z1,int color,int light){
        Vector3f[] corners=new Vector3f[8];for(int i=0;i<8;i++)corners[i]=transform.transformPosition((i&1)==0?x0:x1,(i&2)==0?y0:y1,(i&4)==0?z0:z1,new Vector3f());
        for(int[] side:new int[][]{{0,4,6,2},{1,3,7,5},{0,1,5,4},{2,6,7,3},{0,2,3,1},{4,5,7,6}}){
            float[] xyz=new float[12];for(int i=0;i<4;i++){Vector3f p=corners[side[i]];xyz[i*3]=p.x;xyz[i*3+1]=p.y;xyz[i*3+2]=p.z;}
            Vector3f normal=new Vector3f(corners[side[1]]).sub(corners[side[0]]).cross(new Vector3f(corners[side[2]]).sub(corners[side[0]])).normalize();
            output.quad(material,xyz,new float[]{0,0,1,0,1,1,0,1},color,light,normal.x,normal.y,normal.z);
        }
    }
}
