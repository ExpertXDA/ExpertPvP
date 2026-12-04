package dev.expertpvp.replay.render;

import dev.expertpvp.replay.model.EprjModel.SectionPos;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;

/** Pure bounded section payloads and fixed GPU-pool offsets. GPU lifetime/version checks belong to the renderer. */
public final class BoundedSectionMeshCache {
    public static final int MAX_CAPACITY_BYTES=8*1024*1024,MAX_SECTION_BYTES=512*1024,MAX_ENTRIES=512;
    public record Entry(long id,long revision,int gpuOffset,SectionPos section,String contentKey,ReplayMeshWriter.Mesh mesh) {
        /** Each consumer gets an independent read cursor; the private owned bytes never become writable. */
        @Override public ReplayMeshWriter.Mesh mesh(){
            return new ReplayMeshWriter.Mesh(mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN),mesh.vertexCount(),mesh.ranges(),mesh.truncated(),mesh.droppedQuads());
        }
    }
    private record Stored(Entry entry,int bytes) { }
    private final int capacity,maxEntries;
    private final Map<SectionPos,Stored> sections=new LinkedHashMap<>();
    private final NavigableMap<Integer,Integer> free=new TreeMap<>();
    private int used;
    private long nextId=1,nextRevision=1,copyOperations,copiedBytes;

    public BoundedSectionMeshCache(int capacityBytes,int maxEntries){
        if(capacityBytes<0||capacityBytes>MAX_CAPACITY_BYTES||maxEntries<1||maxEntries>MAX_ENTRIES)
            throw new IllegalArgumentException("Section cache cap:0..8MiB and1..512 entries");
        capacity=capacityBytes-capacityBytes%ReplayMeshWriter.QUAD_BYTES;this.maxEntries=maxEntries;
        if(capacity>0)free.put(0,capacity);
    }
    public synchronized Entry get(SectionPos position){Stored stored=sections.get(position);return stored==null?null:stored.entry();}
    public synchronized List<Entry> entries(){return List.copyOf(sections.values().stream().map(Stored::entry).toList());}
    public synchronized int usedBytes(){return used;}public int capacityBytes(){return capacity;}
    public synchronized int size(){return sections.size();}
    public synchronized long copyOperations(){return copyOperations;}public synchronized long copiedBytes(){return copiedBytes;}

    /** Valid input is replaced atomically, including a same-key neighbour rebuild. Capacity failure preserves the old entry. */
    public synchronized boolean put(SectionPos position,String contentKey,ReplayMeshWriter.Mesh mesh){
        Objects.requireNonNull(position);Objects.requireNonNull(contentKey);Objects.requireNonNull(mesh);
        if(contentKey.length()>256)throw new IllegalArgumentException("Section content key cap256");
        ByteBuffer input=mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int bytes=input.remaining();validate(mesh,bytes);
        Stored old=sections.get(position);
        if(old==null&&sections.size()>=maxEntries)return false;
        if((long)used-(old==null?0:old.bytes())+bytes>capacity)return false;
        if(nextRevision==Long.MAX_VALUE||old==null&&nextId==Long.MAX_VALUE)throw new IllegalStateException("Section mesh identity exhausted");

        // Plan against a tiny bounded free-list copy. Neither the live allocator nor old data changes on refusal.
        var planned=new TreeMap<>(free);
        if(old!=null&&old.bytes()>0)release(planned,old.entry().gpuOffset(),old.bytes());
        int offset=0;
        if(bytes>0){
            if(old!=null&&old.bytes()>0&&claim(planned,old.entry().gpuOffset(),bytes))offset=old.entry().gpuOffset();
            else{
                var region=planned.entrySet().stream().filter(entry->entry.getValue()>=bytes).findFirst().orElse(null);
                if(region==null)return false;
                offset=region.getKey();
                if(!claim(planned,offset,bytes))throw new IllegalStateException("Planned section allocation disappeared");
            }
        }
        // All shape/entry/capacity/allocation checks precede the section byte clone.
        ByteBuffer owned=ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN);owned.put(input).flip();
        var snapshot=new ReplayMeshWriter.Mesh(owned,mesh.vertexCount(),mesh.ranges(),mesh.truncated(),mesh.droppedQuads());
        long id=old==null?nextId:old.entry().id();
        var entry=new Entry(id,nextRevision,offset,position,contentKey,snapshot);
        sections.put(position,new Stored(entry,bytes));
        free.clear();free.putAll(planned);
        used+=bytes-(old==null?0:old.bytes());
        if(old==null)nextId++;nextRevision++;
        if(bytes>0){copyOperations++;copiedBytes+=bytes;}
        return true;
    }

    private static void validate(ReplayMeshWriter.Mesh mesh,int bytes){
        if(bytes>MAX_SECTION_BYTES||bytes<0||bytes%ReplayMeshWriter.QUAD_BYTES!=0
            ||mesh.vertexCount()<0||mesh.vertexCount()%6!=0||(long)mesh.vertexCount()*ReplayMeshWriter.VERTEX_BYTES!=bytes)
            throw new IllegalArgumentException("Section mesh stride/512KiB cap");
        if(mesh.ranges().size()>ReplayMeshWriter.MAX_RANGES)throw new IllegalArgumentException("Section mesh material range cap");
        long next=0;
        for(var range:mesh.ranges()){
            if(range==null||range.material()==null||range.firstVertex()!=next||range.vertexCount()<=0||range.vertexCount()%6!=0)
                throw new IllegalArgumentException("Section mesh ranges must cover accepted vertices once in order");
            next+=range.vertexCount();if(next>mesh.vertexCount())throw new IllegalArgumentException("Section draw range outside owned payload");
        }
        if(next!=mesh.vertexCount())throw new IllegalArgumentException("Section mesh vertices are not covered by material ranges");
    }

    private static boolean claim(NavigableMap<Integer,Integer> regions,int offset,int bytes){
        var region=regions.floorEntry(offset);
        if(region==null||offset<region.getKey()||(long)offset+bytes>(long)region.getKey()+region.getValue())return false;
        int start=region.getKey(),end=start+region.getValue();regions.remove(start);
        if(start<offset)regions.put(start,offset-start);
        if(offset+bytes<end)regions.put(offset+bytes,end-offset-bytes);
        return true;
    }
    private static void release(NavigableMap<Integer,Integer> regions,int offset,int bytes){
        int start=offset,end=offset+bytes;var before=regions.floorEntry(start);
        if(before!=null){int previousEnd=before.getKey()+before.getValue();if(previousEnd>start)throw new IllegalStateException("Overlapping free section range");if(previousEnd==start){start=before.getKey();regions.remove(before.getKey());}}
        var after=regions.ceilingEntry(start);
        if(after!=null){if(after.getKey()<end)throw new IllegalStateException("Overlapping free section range");if(after.getKey()==end){end=after.getKey()+after.getValue();regions.remove(after.getKey());}}
        regions.put(start,end-start);
    }

    public synchronized void remove(SectionPos position){
        Stored old=sections.remove(position);if(old==null)return;
        if(old.bytes()>0)release(free,old.entry().gpuOffset(),old.bytes());used-=old.bytes();
    }
    /** Parent resets its GPU upload generation/version map whenever it clears this logical cache. */
    public synchronized void clear(){sections.clear();free.clear();if(capacity>0)free.put(0,capacity);used=0;nextId=nextRevision=1;}
}
