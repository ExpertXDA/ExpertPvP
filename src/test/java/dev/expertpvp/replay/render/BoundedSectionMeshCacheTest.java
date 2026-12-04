package dev.expertpvp.replay.render;

import dev.expertpvp.replay.model.EprjModel.SectionPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.nio.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Byte ownership plus an independent cell-occupancy allocator oracle. No GPU lifetime acceptance is claimed here. */
final class BoundedSectionMeshCacheTest {
    private static final int Q=ReplayMeshWriter.QUAD_BYTES;
    private static final ReplayMaterial MATERIAL=new ReplayMaterial("minecraft:textures/atlas/blocks.png",ReplayMaterial.Layer.OPAQUE);
    private record Input(ByteBuffer writable,ReplayMeshWriter.Mesh mesh) { }
    private static Input mesh(int quads,float value){
        ByteBuffer bytes=ByteBuffer.allocate(quads*Q).order(ByteOrder.LITTLE_ENDIAN);
        for(int offset=0;offset<bytes.capacity();offset+=4)bytes.putFloat(offset,value+offset);
        return new Input(bytes,new ReplayMeshWriter.Mesh(bytes,quads*6,quads==0?List.of():List.of(new ReplayMeshWriter.Range(0,quads*6,MATERIAL)),false,0));
    }
    private static SectionPos pos(int n){return new SectionPos(n-6,-2,3);}

    @Test void cachedPayloadCopiesCallerBytesAndEachReadCursorIsIndependent(){
        var cache=new BoundedSectionMeshCache(8*Q,8);var input=mesh(2,1.25f);
        assertTrue(cache.put(pos(1),"content",input.mesh()));var entry=cache.get(pos(1));
        input.writable().putFloat(0,999);input.mesh().vertices().position(32);
        assertEquals(1.25f,entry.mesh().vertices().getFloat(0));assertEquals(2*Q,entry.mesh().bytes());
        entry.mesh().vertices().position(64);
        assertEquals(2*Q,entry.mesh().bytes());
        assertThrows(ReadOnlyBufferException.class,()->entry.mesh().vertices().putFloat(0,7));
        assertThrows(UnsupportedOperationException.class,()->entry.mesh().ranges().clear());
        assertThrows(UnsupportedOperationException.class,()->cache.entries().clear());
        assertEquals(2*Q,cache.usedBytes());assertEquals(1,cache.copyOperations());
    }

    @Test void sameContentKeyStillCommitsNeighbourRebuildWhileIdAndReusableOffsetStayStable(){
        var cache=new BoundedSectionMeshCache(8*Q,8);
        assertTrue(cache.put(pos(1),"same",mesh(3,1).mesh()));var old=cache.get(pos(1));
        assertTrue(cache.put(pos(1),"same",mesh(1,2).mesh()));var next=cache.get(pos(1));
        assertEquals(old.id(),next.id());assertTrue(next.revision()>old.revision());assertEquals(old.gpuOffset(),next.gpuOffset());
        assertEquals(2,next.mesh().vertices().getFloat(0));assertEquals(Q,cache.usedBytes());
        assertEquals(3*Q+Q,cache.copiedBytes());
    }

    @Test void growthAtomicallyReclaimsItsOldRangeAndCoalescesNeighbours(){
        var cache=new BoundedSectionMeshCache(6*Q,8);
        assertTrue(cache.put(pos(1),"a",mesh(2,1).mesh()));assertTrue(cache.put(pos(2),"b",mesh(2,2).mesh()));assertTrue(cache.put(pos(3),"c",mesh(2,3).mesh()));
        var old=cache.get(pos(1));long copies=cache.copyOperations();
        assertFalse(cache.put(pos(1),"cannot-fit",mesh(3,9).mesh()));
        assertSame(old,cache.get(pos(1)));assertEquals(copies,cache.copyOperations());assertEquals(6*Q,cache.usedBytes());
        cache.remove(pos(2));assertTrue(cache.put(pos(1),"grown",mesh(3,4).mesh()));
        assertEquals(0,cache.get(pos(1)).gpuOffset());assertEquals(old.id(),cache.get(pos(1)).id());
        assertTrue(cache.put(pos(4),"one",mesh(1,5).mesh()));assertEquals(3*Q,cache.get(pos(4)).gpuOffset());
        cache.remove(pos(1));cache.remove(pos(4));assertTrue(cache.put(pos(5),"coalesced",mesh(4,6).mesh()));
        assertEquals(0,cache.get(pos(5)).gpuOffset());assertEquals(4*Q,cache.get(pos(3)).gpuOffset());assertEquals(6*Q,cache.usedBytes());
    }

    @Test void emptySectionsKeepContentIdentityWithoutConsumingGpuPoolAndEntryCapNeverEvicts(){
        var cache=new BoundedSectionMeshCache(Q,1);
        assertTrue(cache.put(pos(1),"empty-known",mesh(0,0).mesh()));var old=cache.get(pos(1));
        assertEquals(0,cache.usedBytes());assertFalse(cache.put(pos(2),"no-slot",mesh(0,0).mesh()));assertSame(old,cache.get(pos(1)));
        assertTrue(cache.put(pos(1),"new-empty",mesh(0,0).mesh()));assertEquals(old.id(),cache.get(pos(1)).id());assertTrue(cache.get(pos(1)).revision()>old.revision());
        cache.remove(pos(1));assertTrue(cache.put(pos(2),"replacement",mesh(1,7).mesh()));assertNotEquals(old.id(),cache.get(pos(2)).id());
        cache.clear();assertEquals(0,cache.usedBytes());assertEquals(0,cache.size());
        assertTrue(cache.put(pos(3),"new-generation",mesh(1,8).mesh()));assertEquals(1,cache.get(pos(3)).id());assertEquals(0,cache.get(pos(3)).gpuOffset());
    }

    @Test void malformedOversizeAndImpossibleAllocationsRejectBeforeAnyPayloadClone(){
        var cache=new BoundedSectionMeshCache(4*Q,4);assertTrue(cache.put(pos(1),"old",mesh(4,3).mesh()));var old=cache.get(pos(1));long before=cache.copyOperations();
        assertFalse(cache.put(pos(2),"full",mesh(1,4).mesh()));assertEquals(before,cache.copyOperations());assertSame(old,cache.get(pos(1)));
        var oversized=mesh(BoundedSectionMeshCache.MAX_SECTION_BYTES/Q+1,0);
        assertThrows(IllegalArgumentException.class,()->cache.put(pos(1),"oversize",oversized.mesh()));
        var rangeOutside=new ReplayMeshWriter.Mesh(ByteBuffer.allocate(Q),6,List.of(new ReplayMeshWriter.Range(0,12,MATERIAL)),false,0);
        assertThrows(IllegalArgumentException.class,()->cache.put(pos(1),"outside",rangeOutside));
        assertThrows(IllegalArgumentException.class,()->cache.put(pos(1),"x".repeat(257),mesh(1,0).mesh()));
        assertEquals(before,cache.copyOperations());assertSame(old,cache.get(pos(1)));assertEquals(4*Q,cache.usedBytes());
        assertThrows(IllegalArgumentException.class,()->new BoundedSectionMeshCache(8*1024*1024+1,1));
        assertThrows(IllegalArgumentException.class,()->new BoundedSectionMeshCache(Q,513));
    }

    private record Expected(int offset,int quads,long id,long revision,String key) { }
    private static boolean free(int[] cells,int offset,int size){if(offset<0||offset+size>cells.length)return false;for(int i=offset;i<offset+size;i++)if(cells[i]!=-1)return false;return true;}
    @Test @Timeout(10) void deterministicIndependentCellOccupancyOracleFindsNoOverlapsOrAllocatorLoss(){
        int capacity=32,maxEntries=8;var cache=new BoundedSectionMeshCache(capacity*Q+17,maxEntries);
        int[] occupied=new int[capacity];Arrays.fill(occupied,-1);Map<Integer,Expected> expected=new HashMap<>();Random random=new Random(0x51EC710L);long nextId=1,nextRevision=1;
        assertEquals(capacity*Q,cache.capacityBytes());
        for(int operation=0;operation<5000;operation++){
            int actor=random.nextInt(12),kind=random.nextInt(25);
            if(kind==0){cache.clear();expected.clear();Arrays.fill(occupied,-1);nextId=nextRevision=1;}
            else if(kind<6){cache.remove(pos(actor));expected.remove(actor);for(int i=0;i<capacity;i++)if(occupied[i]==actor)occupied[i]=-1;}
            else{
                int quads=random.nextInt(9);Expected previous=expected.get(actor);int[] candidate=occupied.clone();for(int i=0;i<capacity;i++)if(candidate[i]==actor)candidate[i]=-1;
                int offset=-1;
                if(quads==0)offset=0;
                else if(previous!=null&&previous.quads()>0&&free(candidate,previous.offset(),quads))offset=previous.offset();
                else for(int start=0;start+quads<=capacity;start++)if(free(candidate,start,quads)){offset=start;break;}
                boolean accepted=offset>=0&&(previous!=null||expected.size()<maxEntries);String key="content-"+operation;
                assertEquals(accepted,cache.put(pos(actor),key,mesh(quads,operation).mesh()),"op"+operation);
                if(accepted){for(int i=offset;i<offset+quads;i++)candidate[i]=actor;occupied=candidate;expected.put(actor,new Expected(offset,quads,previous==null?nextId++:previous.id(),nextRevision++,key));}
            }
            assertEquals(expected.size(),cache.size());assertEquals(expected.values().stream().mapToInt(Expected::quads).sum()*Q,cache.usedBytes());
            int[] actual=new int[capacity];Arrays.fill(actual,-1);
            for(int id=0;id<12;id++){
                Expected reference=expected.get(id);var entry=cache.get(pos(id));
                if(reference==null){assertNull(entry);continue;}assertNotNull(entry);
                assertEquals(reference.id(),entry.id());assertEquals(reference.revision(),entry.revision());assertEquals(reference.key(),entry.contentKey());
                assertEquals(reference.offset()*Q,entry.gpuOffset());assertEquals(reference.quads()*Q,entry.mesh().bytes());
                for(int cell=reference.offset();cell<reference.offset()+reference.quads();cell++){assertEquals(-1,actual[cell]);actual[cell]=id;}
            }
            assertArrayEquals(occupied,actual,"GPU offset occupancy mismatch op"+operation);
        }
    }
}
