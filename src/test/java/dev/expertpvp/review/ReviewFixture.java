package dev.expertpvp.review;

import dev.expertpvp.analytics.*;
import dev.expertpvp.analytics.AnalyticsModel.*;
import dev.expertpvp.modules.MatchManifest;
import dev.expertpvp.timeline.TimelineStamp;
import java.util.*;

final class ReviewFixture {
    static final UUID SOURCE=UUID.fromString("11111111-1111-1111-1111-111111111111"),SELF=UUID.fromString("22222222-2222-2222-2222-222222222222");
    static final TimelineStamp START=new TimelineStamp(1000,1,5),END=new TimelineStamp(1_000_000,100,40);
    static final KeyMoment HP=new KeyMoment(UUID.fromString("33333333-3333-3333-3333-333333333333"),new TimelineStamp(500_000,50,20),2L,MomentKind.MIN_SELF_HP,Quality.OBSERVED,Set.of(Provenance.CLIENT_OBSERVED),null,50L,Map.of("health",5d),"Минимум наблюдаемого своего HP");
    static MetricResult metric(Double value){return new MetricResult(value,value==null?0d:1d,value==null?0:1,value==null?Quality.UNKNOWN:Quality.OBSERVED,Set.of(Provenance.CLIENT_OBSERVED),"fixture/1","count","Literal archived fixture; no reducer invocation");}
    static MatchSummary summary(){var metrics=Map.of("attack_attempts",metric(4d),"accuracy_percent",metric(null),"self_hp_min",metric(5d));var rounds=List.of(new RoundSummary(1,2000,400000,Outcome.WIN,1,Map.of("attack_attempts",metric(1d))),new RoundSummary(2,500000,900000,Outcome.LOSS,.5,Map.of("attack_attempts",metric(3d),"self_hp_min",metric(5d))));var archive=new Archive(SOURCE,SELF,START,AnalyticsConfig.defaults(),List.of(),END,Outcome.WIN,"OBSERVED",null);return new MatchSummary(SOURCE,SELF,START,END,Outcome.WIN,"OBSERVED","fixture/1",metrics,rounds,List.of(HP),archive,true);}
    static MatchManifest manifest(){UUID recording=UUID.fromString("44444444-4444-4444-4444-444444444444");return new MatchManifest(SOURCE,1,"RECORDED",List.of(new MatchManifest.RoundRef(SOURCE,1,2000,400000L,"WIN","qa",1),new MatchManifest.RoundRef(SOURCE,2,500000,900000L,"LOSS","qa",1)),List.of(new MatchManifest.SegmentRef(recording,SOURCE,recording+".eprj",1000,1_200_000,1,150,true,"MODULE_DISABLED")),true,"INTERRUPTED");}
    static ReviewData data(){return new ReviewData(SOURCE,START,END,summary(),manifest(),List.of(),true,null);}
    static KeyMoment navigation(){return new KeyMoment(UUID.fromString("55555555-5555-5555-5555-555555555555"),new TimelineStamp(2000,2,6),1L,MomentKind.ROUND_START,Quality.OBSERVED,Set.of(Provenance.SERVER_PROFILE),null,2L,Map.of(),"Начало раунда");}
}
