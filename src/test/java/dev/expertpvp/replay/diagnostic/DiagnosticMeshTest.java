package dev.expertpvp.replay.diagnostic;

import dev.expertpvp.replay.p0.ReplayCamera;
import dev.expertpvp.replay.p0.ReplayViewportRenderer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import static org.junit.jupiter.api.Assertions.*;

/** Pure triangle/upload boundary tests; actual GPU pixels are independently checked by client tests. */
final class DiagnosticMeshTest {
    private static ByteBuffer staging(){return ByteBuffer.allocate(256*1024);}
    @Test void positionsUseNativeByteOrderAndDoNotChangeCallerBufferCursor(){
        var mesh=new DiagnosticMesh();
        mesh.quad(new Vector3f(.25f,.5f,.75f),new Vector3f(1,.5f,.75f),new Vector3f(1,1,.75f),new Vector3f(.25f,1,.75f),2,3,4,0x80ABCDEF);
        ByteBuffer buffer=staging();buffer.position(31);var data=mesh.write(null,buffer);
        assertEquals(31,buffer.position());assertEquals(6,data.vertexCount());
        ByteBuffer vertex=data.vertices().duplicate().order(ByteOrder.nativeOrder());
        assertEquals(2.25f,vertex.getFloat());assertEquals(3.5f,vertex.getFloat());assertEquals(4.75f,vertex.getFloat());
        assertEquals(0xAB,vertex.get()&255);assertEquals(0xCD,vertex.get()&255);assertEquals(0xEF,vertex.get()&255);assertEquals(0x80,vertex.get()&255);
        assertEquals(0,vertex.get());assertEquals(0,vertex.get());assertEquals(127,vertex.get());
    }
    @Test void opaqueOwnedBoxesCullOnlyBackfacesBeforeBoundedUpload(){
        var camera=new ReplayCamera.Snapshot(10,10,10,0,0,58);
        var closed=new DiagnosticMesh();closed.box(0,0,0,1,1,1,0xFFFFFFFF);
        var culled=new DiagnosticMesh(camera);culled.box(0,0,0,1,1,1,0xFFFFFFFF);
        assertEquals(36,closed.write(null,staging()).vertexCount());assertEquals(18,culled.write(null,staging()).vertexCount());
        var rotated=new DiagnosticMesh(camera);rotated.box(new Matrix4f().rotateY(.3f),0,0,0,1,1,1,0xFFFFFFFF);
        assertEquals(18,rotated.write(null,staging()).vertexCount());assertFalse(culled.truncated());
    }
    @Test void oversizedSceneFlagsTruncationAndCannotOverwriteStaging(){
        var mesh=new DiagnosticMesh();
        for(int i=0;i<1000;i++)mesh.box(i,0,0,1,1,1,0xFFFFFFFF);
        var data=mesh.write(null,staging());assertTrue(mesh.truncated());assertTrue(data.bytes()<=256*1024);
        assertEquals(0,data.vertexCount()%3);assertEquals(data.vertexCount()*20,data.bytes());
    }
    @Test void transparentFacesSortFarToNearWithoutChangingTheirColors(){
        var mesh=new DiagnosticMesh();
        for(int z:new int[]{1,5})mesh.quad(new Vector3f(0,0,z),new Vector3f(1,0,z),new Vector3f(1,1,z),new Vector3f(0,1,z),0,0,0,z==5?0x80FF0000:0x800000FF);
        var data=mesh.write(new ReplayCamera.Snapshot(0,0,0,0,0,58),staging());
        var bytes=data.vertices().duplicate().order(ByteOrder.nativeOrder());
        assertEquals(5,bytes.getFloat(8));assertEquals(255,bytes.get(12)&255);
        assertEquals(1,bytes.getFloat(6*20+8));assertEquals(255,bytes.get(6*20+14)&255);
    }
    @Test void geometryEvidenceCopiesOnlyAcceptedFacesWithLocalCoordinatesAndFixedLittleEndian(){
        var mesh=new DiagnosticMesh(new ReplayCamera.Snapshot(0,0,10,0,0,58));
        var a=new Vector3f(0,0,0);var b=new Vector3f(1,0,0);var c=new Vector3f(1,1,0);var d=new Vector3f(0,1,0);
        mesh.quad(a,b,c,d,2,3,4,0xFFFFFFFF);mesh.quad(d,c,b,a,2,3,4,0xFFFFFFFF);
        assertEquals(1,mesh.quads());assertEquals(0,mesh.droppedQuads());
        var evidence=mesh.copyPositionBytes(0,mesh.quads(),2,3,4);assertEquals(48,evidence.size());
        var local=ByteBuffer.wrap(evidence.array()).order(ByteOrder.LITTLE_ENDIAN);
        float[] expected={0,0,0,1,0,0,1,1,0,0,1,0};for(float coordinate:expected)assertEquals(coordinate,local.getFloat());
        byte[] mutable=evidence.array();mutable[0]=127;
        assertEquals(0,evidence.at(0));assertEquals(0,mesh.copyPositionBytes(0,1,2,3,4).at(0));
        assertEquals(0,mesh.copyPositionBytes(1,1,2,3,4).size());
        assertThrows(IllegalArgumentException.class,()->mesh.copyPositionBytes(0,2,0,0,0));
        assertThrows(IllegalArgumentException.class,()->mesh.copyPositionBytes(-1,0,0,0,0));
    }
    @Test void geometryEvidenceCannotIncludeFacesRejectedByTheMeshCap(){
        var mesh=new DiagnosticMesh();var a=new Vector3f();var b=new Vector3f(1,0,0);var c=new Vector3f(1,1,0);var d=new Vector3f(0,1,0);
        int cap=ReplayViewportRenderer.MAX_MESH_BYTES/(6*ReplayViewportRenderer.VERTEX_BYTES);
        for(int i=0;i<cap+5;i++)mesh.quad(a,b,c,d,0,0,0,0xFFFFFFFF);
        assertTrue(mesh.truncated());assertEquals(cap,mesh.quads());assertEquals(5,mesh.droppedQuads());
        assertEquals(cap*48,mesh.copyPositionBytes(0,mesh.quads(),0,0,0).size());
        assertEquals(48,mesh.copyPositionBytes(cap-1,cap,0,0,0).size());
        assertEquals(cap*6,mesh.write(null,staging()).vertexCount());
    }
}
