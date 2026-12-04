package dev.expertpvp.replay.playback;

import dev.expertpvp.replay.model.EprjModel.*;
import static dev.expertpvp.replay.model.EprjModel.COMBAT_OBSERVATION_ADAPTER;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** Worker-computed content keys. Object identity and actor animation do not invalidate section geometry. */
public record WorldContentIdentity(String hash,String headerHash,Map<SectionPos,String> sections) {
    public WorldContentIdentity{
        if(hash==null||!hash.matches("[0-9a-f]{64}")||headerHash==null||!headerHash.matches("[0-9a-f]{64}")||sections.size()>512)throw new IllegalArgumentException("World content identity");
        sections=Map.copyOf(sections);for(String key:sections.values())if(!key.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("Section identity");
    }
    public static WorldContentIdentity compute(UUID recordingId,SceneSnapshot scene){
        Objects.requireNonNull(recordingId);Objects.requireNonNull(scene);Stamp neutral=new Stamp(0,1,0);
        // Capture bounds and input/analytics metadata do not change block geometry.
        // Their changing payloads used to restart every section job on clicks, ping samples and chunk-edge crossings.
        var header=new SceneSnapshot(neutral,scene.epoch(),null,Map.of(),Map.of(),List.of(),scene.visuals().stream()
            .filter(v->v.scope()==VisualScope.EPOCH&&!Set.of(dev.expertpvp.replay.capture.CaptureBoundsV1.KEY,COMBAT_OBSERVATION_ADAPTER).contains(v.attachment().adapterKey())).toList(),scene.gaps().stream().filter(g->g.scope()==GapScope.ALL||g.scope()==GapScope.EPOCH).toList(),0);
        String headerHash=hash(recordingId+":"+header.canonicalHash());var sections=new TreeMap<SectionPos,String>(SceneSnapshot.SECTION_ORDER);
        for(var entry:scene.sections().entrySet()){
            SectionPos pos=entry.getKey();
            var section=new SceneSnapshot(neutral,scene.epoch(),null,Map.of(pos,entry.getValue()),Map.of(),List.of(),
                scene.visuals().stream().filter(v->v.scope()==VisualScope.SECTION&&v.section()!=null&&v.section().pos().equals(pos)).toList(),
                scene.gaps().stream().filter(g->g.scope()==GapScope.SECTION&&g.section()!=null&&g.section().pos().equals(pos)).toList(),0);
            sections.put(entry.getKey(),section.canonicalHash());
        }
        StringBuilder root=new StringBuilder(headerHash);for(var entry:sections.entrySet())root.append('|').append(entry.getKey().x()).append(',').append(entry.getKey().y()).append(',').append(entry.getKey().z()).append(':').append(entry.getValue());
        return new WorldContentIdentity(hash(root.toString()),headerHash,sections);
    }
    private static String hash(String input){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
}
