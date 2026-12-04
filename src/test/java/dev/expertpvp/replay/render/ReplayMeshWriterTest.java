package dev.expertpvp.replay.render;

import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReplayMeshWriterTest {
    private static final ReplayMaterial MATERIAL=new ReplayMaterial("minecraft:textures/atlas/blocks.png",ReplayMaterial.Layer.CUTOUT);
    private static void quad(ReplayMeshWriter output,ReplayMaterial material,float z){output.quad(material,new float[]{0,0,z,1,0,z,1,1,z,0,1,z},new float[]{.125f,.25f,.5f,.25f,.5f,.75f,.125f,.75f},0x80402010,0x00A00050,0,0,1);}
    @Test void actualCopiedVertexUsesExactBlockStrideAndChannelOrder(){
        var output=new ReplayMeshWriter(384);quad(output,MATERIAL,3);var mesh=output.mesh();
        assertEquals(6,mesh.vertexCount());assertEquals(192,mesh.bytes());var bytes=mesh.vertices().order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0,bytes.getFloat(0));assertEquals(0,bytes.getFloat(4));assertEquals(3,bytes.getFloat(8));
        assertEquals(0x40,bytes.get(12)&255);assertEquals(0x20,bytes.get(13)&255);assertEquals(0x10,bytes.get(14)&255);assertEquals(0x80,bytes.get(15)&255);
        assertEquals(.125f,bytes.getFloat(16));assertEquals(.25f,bytes.getFloat(20));assertEquals(80,bytes.getShort(24)&65535);assertEquals(160,bytes.getShort(26)&65535);
        assertEquals(0,bytes.get(28));assertEquals(0,bytes.get(29));assertEquals(127,bytes.get(30));assertTrue(bytes.isReadOnly());
    }
    @Test void capacityRefusesWholeQuadAndNeverCountsDroppedVertices(){
        var output=new ReplayMeshWriter(200);quad(output,MATERIAL,1);quad(output,MATERIAL,2);var mesh=output.mesh();
        assertEquals(192,mesh.bytes());assertEquals(6,mesh.vertexCount());assertEquals(1,output.quads());assertEquals(1,mesh.droppedQuads());assertTrue(mesh.truncated());
        assertEquals(6,mesh.ranges().getFirst().vertexCount());
    }
    @Test void immediateNativeConsumerFlushesLastVertexBeforeAnotherMaterial(){
        var output=new ReplayMeshWriter(384);var consumer=output.vertexConsumer(MATERIAL);
        for(int i=0;i<4;i++)consumer.addVertex(i,2,3).setColor(255,128,64,255).setUv(.5f,.25f).setLight(0x00F00020).setNormal(0,1,0);
        output.finish();assertEquals(1,output.quads());
        var second=new ReplayMaterial("minecraft:textures/entity/trident.png",ReplayMaterial.Layer.CUTOUT);quad(output,second,4);
        assertEquals(2,output.mesh().ranges().size());assertEquals(12,output.mesh().vertexCount());
    }
    @Test void translucentSortingUsesAcceptedWorldPositionsAndPreservesTheirMaterials(){
        var source=new ReplayMeshWriter(384);var a=new ReplayMaterial("minecraft:a",ReplayMaterial.Layer.TRANSLUCENT);var b=new ReplayMaterial("minecraft:b",ReplayMaterial.Layer.FLUID);
        quad(source,a,1);quad(source,b,10);var sorted=new ReplayMeshWriter(384);sorted.appendSorted(source.mesh(),0,0,0);var mesh=sorted.mesh();
        assertEquals(10,mesh.vertices().order(ByteOrder.LITTLE_ENDIAN).getFloat(8));assertEquals(b,mesh.ranges().getFirst().material());assertEquals(a,mesh.ranges().getLast().material());
    }
    @Test void textureIdentityCannotBeAnExternalUrlOrAbsolutePath(){
        assertThrows(IllegalArgumentException.class,()->new ReplayMaterial("https://skin.invalid/a.png",ReplayMaterial.Layer.CUTOUT));
        assertThrows(IllegalArgumentException.class,()->new ReplayMaterial("minecraft:/textures/player.png",ReplayMaterial.Layer.CUTOUT));
        assertThrows(IllegalArgumentException.class,()->new ReplayMaterial("minecraft:textures/../player.png",ReplayMaterial.Layer.CUTOUT));
    }
}
