package dev.expertpvp.review;

import dev.expertpvp.analytics.AnalyticsModel.*;
import dev.expertpvp.modules.MatchManifest;
import dev.expertpvp.timeline.TimelineStamp;
import java.util.*;

/** Closed logical-match inputs; no collector, player worker or live game objects. */
public record ReviewData(UUID sourceMatchId,TimelineStamp logicalStart,TimelineStamp logicalEnd,
                         SummaryView summary,MatchManifest manifest,List<KeyMoment> navigationMoments,
                         boolean finalized,String kit,boolean imported){
    public ReviewData(UUID sourceMatchId,TimelineStamp logicalStart,TimelineStamp logicalEnd,
                      SummaryView summary,MatchManifest manifest,List<KeyMoment> navigationMoments,
                      boolean finalized,String kit){
        this(sourceMatchId,logicalStart,logicalEnd,summary,manifest,navigationMoments,finalized,kit,false);
    }
    public ReviewData{
        Objects.requireNonNull(sourceMatchId);Objects.requireNonNull(logicalStart);Objects.requireNonNull(logicalEnd);
        navigationMoments=List.copyOf(navigationMoments);
        if(!finalized||logicalEnd.compareTo(logicalStart)<0||summary==null&&manifest==null)throw new IllegalArgumentException("Обзор доступен после завершения матча с данными");
        if(summary!=null&&(!sourceMatchId.equals(summary.matchId())||summary.end().compareTo(summary.start())<0))throw new IllegalArgumentException("Сводка относится к другому матчу");
        if(navigationMoments.size()>8192)throw new IllegalArgumentException("Слишком много отметок");
        if(summary==null)for(var moment:navigationMoments)if(!Set.of(MomentKind.ROUND_START,MomentKind.ROUND_END,MomentKind.MATCH_END,MomentKind.MANUAL).contains(moment.kind()))throw new IllegalArgumentException("Навигация записи не содержит аналитических оценок");
        if(kit!=null){kit=kit.strip();if(kit.isEmpty())kit=null;else if(kit.length()>128||kit.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Неверное название кита");}
        if(summary!=null){var ids=new HashSet<>(summary.metrics().keySet());for(var round:summary.rounds())ids.addAll(round.metrics().keySet());if(ids.size()>64)throw new IllegalArgumentException("Сводка содержит больше 64 показателей");}
    }
    public boolean analyticsAvailable(){return summary!=null;}
    public boolean recordingAvailable(){return manifest!=null&&manifest.segments().stream().anyMatch(segment->segment.sourceMatchId().equals(sourceMatchId));}
    public boolean partial(){return summary!=null&&summary.partial()||manifest!=null&&manifest.partial();}
    public long primaryLastSeq(){long seq=logicalEnd.eventSeq();if(summary!=null)seq=Math.max(seq,summary.end().eventSeq());if(manifest!=null)for(var segment:manifest.segments())if(segment.sourceMatchId().equals(sourceMatchId))seq=Math.max(seq,segment.lastEventSeq());return seq;}
    public long primaryLastTimeUs(){long time=logicalEnd.timeUs();if(summary!=null)time=Math.max(time,summary.end().timeUs());if(manifest!=null)for(var segment:manifest.segments())if(segment.sourceMatchId().equals(sourceMatchId))time=Math.max(time,segment.endUs());return time;}
}
