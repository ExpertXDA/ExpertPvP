package dev.expertpvp.replay.render;

import dev.expertpvp.replay.capture.platform.NativeHumanoidAnimationV1;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SceneSnapshot;
import java.util.*;

/** Pure observed native animation interpolation. No clock, model, world or simulated entity. */
public final class ReplayActorAnimation {
    public record Frame(float walkPosition,float walkSpeed,float ageInTicks,Float swingPhase,Hand swingHand,Float deathTicks,boolean interpolated){}
    private ReplayActorAnimation(){}
    public static Map<TrackRef,Frame> frames(RenderSceneLease lease,Stamp selected,Set<String> fidelity){
        SceneSnapshot before=lease.before(),after=lease.after();Map<TrackRef,NativeHumanoidAnimationV1.Sample> a=samples(before,fidelity),b=after==null?Map.of():samples(after,fidelity);
        Map<TrackRef,Frame> result=new HashMap<>();
        for(var entity:before.entities().values()){
            var type=lease.types().get(entity.typeId());
            if(type!=null&&!type.adapterKey().equals("expertpvp:player")&&!type.adapterKey().equals("expertpvp:living_common"))continue;
            var from=a.get(entity.track());if(from==null){fidelity.add("APPROXIMATE_NATIVE_ANIMATION_SAMPLING");continue;}
            if(selected.timeUs()==from.timeUs()){
                result.put(entity.track(),discrete(entity,from,fidelity));continue;
            }
            var to=b.get(entity.track());
            if(after==null||to==null||!SceneSnapshot.canInterpolate(before,after,entity.track())||to.timeUs()<=from.timeUs()
                ||to.timeUs()-from.timeUs()>100_000||selected.timeUs()<from.timeUs()||selected.timeUs()>to.timeUs()){
                fidelity.add("APPROXIMATE_NATIVE_ANIMATION_SAMPLE_HOLD");continue;
            }
            EntityState next=after.entities().get(entity.track());
            if(selected.timeUs()==to.timeUs()){
                if(selected.eventSeq()<next.lastStamp().eventSeq()){fidelity.add("ANIMATION_EVENT_BOUNDARY_HOLD");continue;}
                result.put(entity.track(),discrete(next,to,fidelity));continue;
            }
            double fraction=(selected.timeUs()-from.timeUs())/(double)(to.timeUs()-from.timeUs());
            float position=lerp(from.rawWalkPosition(),to.rawWalkPosition(),fraction),speed=Math.min(1,lerp(from.walkSpeed(),to.walkSpeed(),fraction));
            if(to.rawWalkPosition()<from.rawWalkPosition()){position=from.rawWalkPosition();speed=Math.min(from.walkSpeed(),1);fidelity.add("NATIVE_WALK_RESET_HOLD");}
            float age=entity.fields().ageUs()==null?0:entity.fields().ageUs()/50_000f;
            if(entity.fields().ageUs()!=null&&next.fields().ageUs()!=null)age=lerp(entity.fields().ageUs()/50_000f,next.fields().ageUs()/50_000f,fraction);else fidelity.add("UNKNOWN_NATIVE_ANIMATION_AGE");
            Animation x=channel(entity,AnimationChannel.SWING),y=channel(next,AnimationChannel.SWING);Float swing=null;Hand hand=x==null?Hand.NONE:x.hand();
            if(x!=null&&y!=null&&x.durationUs()==0&&y.durationUs()==0&&x.hand()==y.hand()){
                float delta=y.phase()-x.phase();
                if(delta>=0)swing=lerp(x.phase(),y.phase(),fraction);
                else if(to.clientTickSeq()-from.clientTickSeq()==1&&x.hand()!=Hand.NONE){float phase=x.phase()+(delta+1)*(float)fraction;swing=phase>=1?phase-1:phase;}
                else fidelity.add("APPROXIMATE_SWING_SAMPLE_HOLD");
            }
            Animation dx=channel(entity,AnimationChannel.DEATH),dy=channel(next,AnimationChannel.DEATH);Float death=null;
            if(dx!=null&&dy!=null&&dx.durationUs()==0&&dy.durationUs()==0){
                if(dx.phase()==0)death=0f;
                else if(dy.phase()>=dx.phase())death=lerp(dx.phase(),dy.phase(),fraction)*20;
            }
            result.put(entity.track(),new Frame(position,speed,age,swing,hand,death,true));
        }
        return Map.copyOf(result);
    }
    private static Frame discrete(EntityState entity,NativeHumanoidAnimationV1.Sample sample,Set<String> fidelity){
        if(entity.fields().ageUs()==null)fidelity.add("UNKNOWN_NATIVE_ANIMATION_AGE");
        Animation swing=channel(entity,AnimationChannel.SWING),death=channel(entity,AnimationChannel.DEATH);
        return new Frame(sample.rawWalkPosition(),Math.min(sample.walkSpeed(),1),entity.fields().ageUs()==null?0:entity.fields().ageUs()/50_000f,
            swing!=null&&swing.durationUs()==0?swing.phase():null,swing==null?Hand.NONE:swing.hand(),death!=null&&death.durationUs()==0?death.phase()*20:null,false);
    }
    private static Animation channel(EntityState entity,AnimationChannel channel){for(Animation animation:entity.animations())if(animation.channel()==channel)return animation;return null;}
    private static Map<TrackRef,NativeHumanoidAnimationV1.Sample> samples(SceneSnapshot scene,Set<String> fidelity){
        Map<TrackRef,NativeHumanoidAnimationV1.Sample> result=new HashMap<>();
        for(var event:scene.visuals())if(event.track()!=null&&NativeHumanoidAnimationV1.KEY.equals(event.attachment().adapterKey())){
            try{
                var sample=NativeHumanoidAnimationV1.decode(event.attachment());
                if(sample.timeUs()>scene.stamp().timeUs()||sample.clientTickSeq()>scene.stamp().clientTickSeq())throw new IllegalArgumentException("Future native sample");
                result.put(event.track(),sample);
            }catch(IllegalArgumentException invalid){fidelity.add("UNSUPPORTED_NATIVE_WALK_ADAPTER");}
        }
        return result;
    }
    private static float lerp(float a,float b,double fraction){return (float)(a*(1-fraction)+b*fraction);}
}
