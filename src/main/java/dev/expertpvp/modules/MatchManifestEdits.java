package dev.expertpvp.modules;

import java.util.*;
import static dev.expertpvp.modules.MatchManifest.*;

/** Pure sidecar revisions; no filesystem, packet, world or source timestamp mutation. */
public final class MatchManifestEdits {
    private MatchManifestEdits(){}
    public static MatchManifest merge(List<MatchManifest> sources){
        if(sources.size()<2||sources.size()>256)throw new IllegalArgumentException("Choose 2..256 source views");
        List<RoundRef> rounds=new ArrayList<>();LinkedHashMap<UUID,SegmentRef> segments=new LinkedHashMap<>();long revision=1;boolean partial=false;
        for(MatchManifest source:sources){
            revision=Math.max(revision,Math.addExact(source.revision(),1));partial|=source.partial();rounds.addAll(source.rounds());
            for(SegmentRef segment:source.segments()){
                SegmentRef previous=segments.putIfAbsent(segment.recordingId(),segment);if(previous!=null&&!previous.equals(segment))throw new IllegalArgumentException("Conflicting recording reference");
            }
        }
        return new MatchManifest(UUID.randomUUID(),revision,"MANUAL_MERGE",rounds,List.copyOf(segments.values()),partial,"Original source identities/timestamps retained");
    }
    public static List<MatchManifest> split(MatchManifest source,Set<RoundKey> firstGroup){
        Objects.requireNonNull(source);firstGroup=Set.copyOf(firstGroup);
        Set<RoundKey> available=new HashSet<>();for(RoundRef round:source.rounds())available.add(round.key());
        if(firstGroup.isEmpty()||firstGroup.size()==available.size()||!available.containsAll(firstGroup))throw new IllegalArgumentException("Choose a nonempty proper source round subset");
        List<RoundRef> first=new ArrayList<>(),second=new ArrayList<>();
        for(RoundRef round:source.rounds())(firstGroup.contains(round.key())?first:second).add(round);
        return List.of(view(source,first),view(source,second));
    }
    private static MatchManifest view(MatchManifest source,List<RoundRef> rounds){
        Set<UUID> sourceMatches=new HashSet<>();for(RoundRef round:rounds)sourceMatches.add(round.sourceMatchId());
        List<SegmentRef> segments=source.segments().stream().filter(s->sourceMatches.contains(s.sourceMatchId())).toList();
        return new MatchManifest(UUID.randomUUID(),Math.addExact(source.revision(),1),"MANUAL_SPLIT",rounds,segments,source.partial(),"Source files shared; selected round bounds define this view");
    }
}
