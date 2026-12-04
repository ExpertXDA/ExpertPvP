package dev.expertpvp.replay.render;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Bounded immediate quad sink. Exact DefaultVertexFormat.BLOCK, triangles,32 bytes/vertex. */
public final class ReplayMeshWriter {
    public static final int VERTEX_BYTES=32,QUAD_BYTES=192,MAX_CAPACITY=8*1024*1024,MAX_RANGES=8192;
    private static final int[] TRIANGLES={0,1,2,0,2,3},CORNERS={0,1,2,5};
    public record Range(int firstVertex,int vertexCount,ReplayMaterial material){
        public Range{Objects.requireNonNull(material);if(firstVertex<0||vertexCount<0||firstVertex%6!=0||vertexCount%6!=0)throw new IllegalArgumentException("Quad draw range");}
    }
    public record Mesh(ByteBuffer vertices,int vertexCount,List<Range> ranges,boolean truncated,long droppedQuads){
        public Mesh{
            Objects.requireNonNull(vertices);ranges=List.copyOf(ranges);
            if(vertexCount<0||vertexCount%6!=0||vertices.remaining()!=(long)vertexCount*VERTEX_BYTES)throw new IllegalArgumentException("Textured mesh stride");
            vertices=vertices.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
        }
        public int bytes(){return vertices.remaining();}
    }
    private static final class MutableRange {
        final int first;int count;final ReplayMaterial material;
        MutableRange(int first,ReplayMaterial material){this.first=first;this.material=material;}
    }
    private final ByteBuffer data;
    private final List<MutableRange> ranges=new ArrayList<>();
    private final float[] quad=new float[4*8];
    private final int[] colors=new int[4],lights=new int[4];
    private final Sink sink=new Sink();
    private ReplayMaterial material;
    private int pendingVertices;
    private boolean truncated;
    private long dropped;
    public ReplayMeshWriter(int capacityBytes){
        if(capacityBytes<QUAD_BYTES||capacityBytes>MAX_CAPACITY)throw new IllegalArgumentException("Mesh byte cap");
        data=ByteBuffer.allocate(capacityBytes/QUAD_BYTES*QUAD_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    }
    public void begin(){data.clear();ranges.clear();pendingVertices=0;sink.pending=false;material=null;truncated=false;dropped=0;}
    public int capacityBytes(){return data.capacity();}
    public int bytes(){return data.position();}
    public int quads(){return data.position()/QUAD_BYTES;}
    public boolean truncated(){return truncated;}
    public long droppedQuads(){return dropped;}
    public VertexConsumer vertexConsumer(ReplayMaterial next){finish();material=Objects.requireNonNull(next);return sink;}
    /** Native consumers complete the previous vertex when another starts; finish copies the final one. */
    public void finish(){
        sink.complete();
        if(pendingVertices!=0){pendingVertices=0;truncated=true;dropped++;}
    }
    public void quad(ReplayMaterial next,float[] xyz,float[] uv,int color,int light,float nx,float ny,float nz){
        finish();material=Objects.requireNonNull(next);
        if(xyz.length!=12||uv.length!=8)throw new IllegalArgumentException("Quad coordinates");
        for(int i=0;i<4;i++){
            int p=i*8;quad[p]=xyz[i*3];quad[p+1]=xyz[i*3+1];quad[p+2]=xyz[i*3+2];quad[p+3]=uv[i*2];quad[p+4]=uv[i*2+1];
            quad[p+5]=nx;quad[p+6]=ny;quad[p+7]=nz;colors[i]=color;lights[i]=light;
        }
        commit();
    }
    private void commit(){
        boolean same=!ranges.isEmpty()&&ranges.getLast().material.equals(material);
        if(data.remaining()<QUAD_BYTES||!same&&ranges.size()>=MAX_RANGES){truncated=true;dropped++;return;}
        for(float f:quad)if(!Float.isFinite(f))throw new IllegalArgumentException("Nonfinite copied model vertex");
        if(!same)ranges.add(new MutableRange(data.position()/VERTEX_BYTES,material));
        MutableRange range=ranges.getLast();range.count+=6;
        for(int i:TRIANGLES){
            int p=i*8,c=colors[i],l=lights[i];
            data.putFloat(quad[p]).putFloat(quad[p+1]).putFloat(quad[p+2]);
            data.put((byte)(c>>16)).put((byte)(c>>8)).put((byte)c).put((byte)(c>>>24));
            data.putFloat(quad[p+3]).putFloat(quad[p+4]);
            data.putShort((short)(l&65535)).putShort((short)(l>>>16));
            data.put(normal(quad[p+5])).put(normal(quad[p+6])).put(normal(quad[p+7])).put((byte)0);
        }
    }
    private static byte normal(float f){return (byte)Math.round(Math.clamp(f,-1,1)*127);}
    public Mesh mesh(){
        finish();ByteBuffer view=data.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);view.flip();
        List<Range> output=new ArrayList<>(ranges.size());for(MutableRange r:ranges)output.add(new Range(r.first,r.count,r.material));
        return new Mesh(view,data.position()/VERTEX_BYTES,output,truncated,dropped);
    }
    /** Copies already accepted quads; a capacity refusal never leaves half a face. */
    public void append(Mesh mesh){
        finish();ByteBuffer input=mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN);
        for(Range range:mesh.ranges()){
            material=range.material();
            for(int first=range.firstVertex();first<range.firstVertex()+range.vertexCount();first+=6){
                boolean same=!ranges.isEmpty()&&ranges.getLast().material.equals(material);
                if(data.remaining()<QUAD_BYTES||!same&&ranges.size()>=MAX_RANGES){truncated=true;dropped+=(range.firstVertex()+range.vertexCount()-first)/6;break;}
                if(!same)ranges.add(new MutableRange(data.position()/VERTEX_BYTES,material));
                input.position(first*VERTEX_BYTES);input.limit(first*VERTEX_BYTES+QUAD_BYTES);data.put(input);input.limit(mesh.bytes());ranges.getLast().count+=6;
            }
        }
        if(mesh.truncated())truncated=true;dropped+=mesh.droppedQuads();
    }
    /** Stable far-to-near ordering of actual translucent quads, copied into an independent bounded writer. */
    public void appendSorted(Mesh mesh,float cameraX,float cameraY,float cameraZ){
        finish();ByteBuffer input=mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN);
        record Face(int vertex,ReplayMaterial material,double distance){}
        List<Face> faces=new ArrayList<>(mesh.vertexCount()/6);
        for(Range range:mesh.ranges())for(int v=range.firstVertex();v<range.firstVertex()+range.vertexCount();v+=6){
            float x=0,y=0,z=0;for(int i:CORNERS){int offset=(v+i)*VERTEX_BYTES;x+=input.getFloat(offset);y+=input.getFloat(offset+4);z+=input.getFloat(offset+8);}
            double dx=x/4-cameraX,dy=y/4-cameraY,dz=z/4-cameraZ;faces.add(new Face(v,range.material(),dx*dx+dy*dy+dz*dz));
        }
        faces.sort(Comparator.comparingDouble(Face::distance).reversed());
        for(Face face:faces){
            material=face.material();boolean same=!ranges.isEmpty()&&ranges.getLast().material.equals(material);
            if(data.remaining()<QUAD_BYTES||!same&&ranges.size()>=MAX_RANGES){truncated=true;dropped++;continue;}
            if(!same)ranges.add(new MutableRange(data.position()/VERTEX_BYTES,material));
            input.position(face.vertex()*VERTEX_BYTES);input.limit(face.vertex()*VERTEX_BYTES+QUAD_BYTES);data.put(input);input.limit(mesh.bytes());ranges.getLast().count+=6;
        }
        if(mesh.truncated())truncated=true;dropped+=mesh.droppedQuads();
    }
    private final class Sink implements VertexConsumer {
        boolean pending;float x,y,z,u,v,nx,ny=1,nz;int color=0xFFFFFFFF,light=0x00F000F0;
        void complete(){
            if(!pending)return;pending=false;int p=pendingVertices*8;
            quad[p]=x;quad[p+1]=y;quad[p+2]=z;quad[p+3]=u;quad[p+4]=v;quad[p+5]=nx;quad[p+6]=ny;quad[p+7]=nz;
            colors[pendingVertices]=color;lights[pendingVertices]=light;
            if(++pendingVertices==4){pendingVertices=0;commit();}
        }
        public VertexConsumer addVertex(float x,float y,float z){complete();this.x=x;this.y=y;this.z=z;pending=true;return this;}
        public VertexConsumer setColor(int r,int g,int b,int a){color=(a&255)<<24|(r&255)<<16|(g&255)<<8|(b&255);return this;}
        public VertexConsumer setColor(int argb){color=argb;return this;}
        public VertexConsumer setUv(float u,float v){this.u=u;this.v=v;return this;}
        public VertexConsumer setUv1(int u,int v){return this;}
        public VertexConsumer setUv2(int block,int sky){light=(block&65535)|sky<<16;return this;}
        public VertexConsumer setNormal(float x,float y,float z){nx=x;ny=y;nz=z;return this;}
        public VertexConsumer setLineWidth(float width){return this;}
    }
}
