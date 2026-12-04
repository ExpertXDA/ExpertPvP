package dev.expertpvp.replay.diagnostic;

import dev.expertpvp.replay.p0.ReplayCamera;
import dev.expertpvp.replay.p0.ReplayViewportRenderer.MeshData;
import dev.expertpvp.replay.p0.ReplayViewportRenderer;
import dev.expertpvp.replay.model.EprjModel.Bytes;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Owned bounded diagnostic triangles. Built-in model positions are read, never modified. */
final class DiagnosticMesh {
    private record Face(float[] points,float nx,float ny,float nz,int color,float x,float y,float z) { }
    private static final int FACE_BYTES=6*ReplayViewportRenderer.VERTEX_BYTES;
    private final List<Face> faces=new ArrayList<>();
    private final ReplayCamera.Snapshot cullFrom;
    private boolean truncated;
    private long droppedQuads;
    DiagnosticMesh(){this(null);}
    DiagnosticMesh(ReplayCamera.Snapshot cullFrom){this.cullFrom=cullFrom;}
    int quads(){return faces.size();}
    boolean truncated(){return truncated;}
    long droppedQuads(){return droppedQuads;}
    /** Immutable evidence copied from accepted faces, before optional draw-order sorting. */
    Bytes copyPositionBytes(int fromFace,int toFace,float subtractX,float subtractY,float subtractZ){
        if(fromFace<0||toFace<fromFace||toFace>faces.size())throw new IllegalArgumentException("Accepted face range outside mesh");
        if(fromFace==toFace)return Bytes.EMPTY;
        ByteBuffer bytes=ByteBuffer.allocate((toFace-fromFace)*48).order(ByteOrder.LITTLE_ENDIAN);
        for(int f=fromFace;f<toFace;f++){
            float[] points=faces.get(f).points;
            for(int vertex=0;vertex<4;vertex++)bytes.putFloat(points[vertex*3]-subtractX)
                .putFloat(points[vertex*3+1]-subtractY).putFloat(points[vertex*3+2]-subtractZ);
        }
        return new Bytes(bytes.array());
    }
    void quad(Vector3fc a,Vector3fc b,Vector3fc c,Vector3fc d,float ox,float oy,float oz,int color){
        quad(new float[]{a.x()+ox,a.y()+oy,a.z()+oz,b.x()+ox,b.y()+oy,b.z()+oz,
            c.x()+ox,c.y()+oy,c.z()+oz,d.x()+ox,d.y()+oy,d.z()+oz},color);
    }
    private void quad(float[] p,int color){
        Vector3f u=new Vector3f(p[3]-p[0],p[4]-p[1],p[5]-p[2]);
        Vector3f v=new Vector3f(p[6]-p[0],p[7]-p[1],p[8]-p[2]);
        Vector3f n=u.cross(v);if(n.lengthSquared()>1e-12f)n.normalize();else n.set(0,1,0);
        float x=(p[0]+p[3]+p[6]+p[9])/4,y=(p[1]+p[4]+p[7]+p[10])/4,z=(p[2]+p[5]+p[8]+p[11])/4;
        if(cullFrom!=null&&n.x*(cullFrom.x()-x)+n.y*(cullFrom.y()-y)+n.z*(cullFrom.z()-z)<=0)return;
        if(faces.size()>=ReplayViewportRenderer.MAX_MESH_BYTES/FACE_BYTES){truncated=true;droppedQuads++;return;}
        faces.add(new Face(p,n.x,n.y,n.z,color,x,y,z));
    }
    void box(Matrix4f transform,float x0,float y0,float z0,float x1,float y1,float z1,int color){
        float[][] corners=new float[8][3];
        for(int i=0;i<8;i++){
            Vector3f p=transform.transformPosition((i&1)==0?x0:x1,(i&2)==0?y0:y1,(i&4)==0?z0:z1,new Vector3f());
            corners[i]=new float[]{p.x,p.y,p.z};
        }
        for(int[] side:new int[][]{{0,4,6,2},{1,3,7,5},{0,1,5,4},{2,6,7,3},{0,2,3,1},{4,5,7,6}}){
            float[] points=new float[12];
            for(int i=0;i<4;i++)System.arraycopy(corners[side[i]],0,points,i*3,3);
            quad(points,color);
        }
    }
    void box(float x,float y,float z,float w,float h,float d,int color){box(new Matrix4f(),x,y,z,x+w,y+h,z+d,color);}
    MeshData write(ReplayCamera.Snapshot camera,ByteBuffer staging){
        if(camera!=null)faces.sort(Comparator.comparingDouble((Face f)->{
            double dx=f.x-camera.x(),dy=f.y-camera.y(),dz=f.z-camera.z();return -(dx*dx+dy*dy+dz*dz);
        }));
        ByteBuffer out=staging.duplicate().order(ByteOrder.nativeOrder());out.clear();
        for(Face face:faces)for(int i:new int[]{0,1,2,2,3,0}){
            out.putFloat(face.points[i*3]).putFloat(face.points[i*3+1]).putFloat(face.points[i*3+2]);
            out.put((byte)(face.color>>16)).put((byte)(face.color>>8)).put((byte)face.color).put((byte)(face.color>>>24));
            out.put((byte)(face.nx*127)).put((byte)(face.ny*127)).put((byte)(face.nz*127)).put((byte)0);
        }
        out.flip();return new MeshData(out,faces.size()*6);
    }
}
