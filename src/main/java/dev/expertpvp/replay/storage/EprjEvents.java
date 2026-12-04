package dev.expertpvp.replay.storage;

import dev.expertpvp.replay.model.EprjModel.*;
import java.util.*;
import static dev.expertpvp.replay.model.EprjModel.FIDELITY_MASK;
import static dev.expertpvp.replay.storage.EprjBinary.*;

/** Exact typed event/checkpoint bodies, independently authored from the frozen wire contract. */
final class EprjEvents {
    private EprjEvents(){}
    static void write(W w,FrameType type,Event e)throws EprjException{
        switch(type){
            case EPOCH_BEGIN->{require(e instanceof EpochBegin,"Epoch event class");epoch(w,(EpochBegin)e);}
            case SECTION_STATE->{require(e instanceof SectionState,"Section state class");section(w,(SectionState)e);}
            case BLOCK_EVENTS->{require(e instanceof BlockChange,"Block change class");BlockChange b=(BlockChange)e;sectionRef(w,b.ref());require(b.localIndex()>=0&&b.localIndex()<4096&&b.beforeStateId()>=0&&b.beforeStateId()<=65535&&b.afterStateId()>0&&b.afterStateId()<=65535,"Block event bounds");w.v32(b.localIndex());w.v32(b.beforeStateId());w.v32(b.afterStateId());w.en(b.provenance());w.nullable(b.correlationId(),W::v64);}
            case SECTION_UNLOAD->{require(e instanceof SectionUnload,"Section unload class");SectionUnload s=(SectionUnload)e;sectionRef(w,s.ref());w.en(s.reason());}
            case ENTITY_EVENTS->entity(w,e);
            case COMBAT_EVENTS->{require(e instanceof CombatEvent,"Combat class");combat(w,(CombatEvent)e);}
            case VISUAL_EVENTS->{require(e instanceof VisualEvent,"Visual event class");visual(w,(VisualEvent)e);}
            case MATCH_ROUND_EVENTS->{require(e instanceof MatchRoundEvent,"Match event class");match(w,(MatchRoundEvent)e);}
            case USER_MARKERS->{require(e instanceof UserMarker,"User marker class");UserMarker m=(UserMarker)e;positive(m.markerId(),"marker id");w.u8(m.remove()?2:1);w.v64(m.markerId());w.v64(m.targetTimeUs());w.nullable(m.targetEventSeq(),W::v64);interval(m.targetTimeUs(),m.rangeEndUs());w.nullable(m.rangeEndUs(),W::v64);w.nullable(m.note(),(o,n)->o.str(n,4096));}
            case GAP->{require(e instanceof GapEvent,"Gap class");gap(w,(GapEvent)e);}
            default->throw new EprjException("FRAME_TYPE","Not an event frame");
        }
    }
    static Event read(R r,FrameType type)throws EprjException{
        r.charge(512);
        Event event=switch(type){
            case EPOCH_BEGIN->epoch(r);
            case SECTION_STATE->section(r);
            case BLOCK_EVENTS->{SectionRef s=sectionRef(r);yield new BlockChange(s.epochId(),s.pos(),s.incarnationId(),r.v32(),r.v32(),r.v32(),r.en(Provenance.class),r.nullable(R::v64));}
            case SECTION_UNLOAD->{SectionRef s=sectionRef(r);yield new SectionUnload(s.epochId(),s.pos(),s.incarnationId(),r.en(Reason.class));}
            case ENTITY_EVENTS->entity(r);
            case COMBAT_EVENTS->combat(r);
            case VISUAL_EVENTS->visual(r);
            case MATCH_ROUND_EVENTS->match(r);
            case USER_MARKERS->{int op=r.u8();require(op==1||op==2,"Unknown marker operation");yield new UserMarker(op==2,r.v64(),r.v64(),r.nullable(R::v64),r.nullable(R::v64),r.nullable(in->in.str(4096)));}
            case GAP->gap(r);
            default->throw new EprjException("FRAME_TYPE","Not an event frame");};
        W validation=new W();write(validation,type,event);return event;
    }
    private static void interval(long start,Long end)throws EprjException{require(start>=0&&(end==null||end>=start),"Invalid interval");}
    private static void resource(String key)throws EprjException{require(key!=null&&key.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")&&!key.contains(".."),"Invalid resource key");}
    private static void epoch(W w,EpochBegin e)throws EprjException{positive(e.epochId(),"epoch id");resource(e.dimensionKey());w.v64(e.epochId());w.str(e.dimensionKey(),256);w.i64(e.originX());w.i64(e.originY());w.i64(e.originZ());w.en(e.reason());w.nullable(e.roundId(),(o,id)->{positive(id,"round id");o.v64(id);});}
    private static EpochBegin epoch(R r)throws EprjException{return new EpochBegin(r.v64(),r.str(256),r.i64(),r.i64(),r.i64(),r.en(Reason.class),r.nullable(R::v64));}
    private static void sectionRef(W w,SectionRef s)throws EprjException{require(s!=null&&s.pos()!=null,"Missing section reference");positive(s.epochId(),"epoch id");positive(s.incarnationId(),"incarnation id");w.v64(s.epochId());w.z32(s.pos().x());w.z32(s.pos().y());w.z32(s.pos().z());w.v64(s.incarnationId());}
    private static SectionRef sectionRef(R r)throws EprjException{return new SectionRef(r.v64(),new SectionPos(r.z32(),r.z32(),r.z32()),r.v64());}
    private static void section(W w,SectionState s)throws EprjException{sectionRef(w,s.ref());positive(s.pageId(),"page id");w.v64(s.pageId());w.v64(s.captureTimeUs());w.v64(s.captureSeq());interval(s.coverageStart(),s.coverageEnd());w.v64(s.coverageStart());w.nullable(s.coverageEnd(),W::v64);w.en(s.coverage());w.en(s.reason());fidelity(w,s.fidelityMask());}
    private static SectionState section(R r)throws EprjException{SectionRef ref=sectionRef(r);return new SectionState(ref.epochId(),ref.pos(),ref.incarnationId(),r.v64(),r.v64(),r.v64(),r.v64(),r.nullable(R::v64),r.en(Coverage.class),r.en(Reason.class),r.v64());}
    private static void track(W w,TrackRef t)throws EprjException{require(t!=null,"Missing track");positive(t.trackId(),"track id");require(t.generation()>=0,"Negative generation");w.v64(t.trackId());w.v64(t.generation());}
    private static TrackRef track(R r)throws EprjException{TrackRef t=new TrackRef(r.v64(),r.v64());positive(t.trackId(),"track id");return t;}
    private static void fidelity(W w,long mask)throws EprjException{require((mask&~FIDELITY_MASK)==0,"Unknown fidelity flags");w.v64(mask);}
    private static void angle(W w,Rotation rotation)throws EprjException{w.u16(rotation.yaw());require(rotation.pitch()!=-32768,"Forbidden pitch -32768");w.i16(rotation.pitch());}
    private static void fields(W w,EntityFields f,boolean spawn)throws EprjException{
        require(f!=null,"Missing entity fields");long mask=(f.position()!=null?1:0)|(f.rotation()!=null?2:0)|(f.bodyHead()!=null?4:0)|(f.velocity()!=null?8:0)|(f.pose()!=null?16:0)|(f.visibility()!=null?32:0)|(f.bounds()!=null?64:0)|(f.scale()!=null?128:0)|(f.ageUs()!=null?256:0)|(f.appearanceRef()!=null?512:0)|(f.fidelityMask()!=null?1024:0);
        require(!spawn||(mask&7)==7,"SPAWN requires position, orientation, body/head");w.v64(mask);
        if(f.position()!=null){w.z32(f.position().xQ());w.z32(f.position().yQ());w.z32(f.position().zQ());}if(f.rotation()!=null)angle(w,f.rotation());if(f.bodyHead()!=null){w.u16(f.bodyHead().bodyYaw());w.u16(f.bodyHead().headYaw());}if(f.velocity()!=null){w.z32(f.velocity().xQ());w.z32(f.velocity().yQ());w.z32(f.velocity().zQ());}
        if(f.pose()!=null)w.en(f.pose());if(f.visibility()!=null){require((f.visibility()&~15)==0,"Unknown visibility flags");w.i32(f.visibility());}
        if(f.bounds()!=null){Bounds b=f.bounds();require(b.minX()<=b.maxX()&&b.minY()<=b.maxY()&&b.minZ()<=b.maxZ()&&b.maxX()-b.minX()<=64&&b.maxY()-b.minY()<=64&&b.maxZ()-b.minZ()<=64,"Invalid bounds extent");for(float n:new float[]{b.minX(),b.minY(),b.minZ(),b.maxX(),b.maxY(),b.maxZ()}){range(n,-64,64);w.f32(n);}}
        if(f.scale()!=null){range(f.scale(),Float.MIN_VALUE,64);w.f32(f.scale());}if(f.ageUs()!=null)w.v64(f.ageUs());if(f.appearanceRef()!=null){require(f.appearanceRef()>0&&f.appearanceRef()<=65535,"Appearance descriptor reference");w.v64(f.appearanceRef());}if(f.fidelityMask()!=null)fidelity(w,f.fidelityMask());
    }
    private static EntityFields fields(R r,boolean spawn)throws EprjException{
        r.charge(256);
        long mask=r.v64();require((mask&~2047L)==0,"Unknown entity field mask");
        EntityFields f=new EntityFields((mask&1)!=0?new Position(r.z32(),r.z32(),r.z32()):null,(mask&2)!=0?new Rotation(r.u16(),r.i16()):null,(mask&4)!=0?new BodyHead(r.u16(),r.u16()):null,(mask&8)!=0?new Velocity(r.z32(),r.z32(),r.z32()):null,(mask&16)!=0?r.en(Pose.class):null,(mask&32)!=0?r.i32():null,(mask&64)!=0?new Bounds(r.f32(),r.f32(),r.f32(),r.f32(),r.f32(),r.f32()):null,(mask&128)!=0?r.f32():null,(mask&256)!=0?r.v64():null,(mask&512)!=0?r.v64():null,(mask&1024)!=0?r.v64():null);
        W validation=new W();fields(validation,f,spawn);return f;
    }
    private static void spawn(W w,EntitySpawn s)throws EprjException{track(w,s.track());require(s.typeId()>0&&s.typeId()<=4096,"Type id");positive(s.epochId(),"epoch id");w.v32(s.typeId());w.v64(s.epochId());w.nullable(s.networkId(),W::z32);w.nullable(s.participantUuid(),W::uuid);fields(w,s.fields(),true);}
    private static EntitySpawn spawn(R r)throws EprjException{return new EntitySpawn(track(r),r.v32(),r.v64(),r.nullable(R::z32),r.nullable(R::uuid),fields(r,true));}
    private static void appearance(W w,Map<EquipmentSlot,Integer> slots)throws EprjException{int mask=0;for(EquipmentSlot slot:slots.keySet())mask|=1<<slot.id();w.u8(mask);for(EquipmentSlot slot:EquipmentSlot.values())if(slots.containsKey(slot)){int ref=slots.get(slot);require(ref>=0&&ref<=65535,"Equipment reference");w.v32(ref);}}
    private static Map<EquipmentSlot,Integer> appearance(R r)throws EprjException{r.charge(256);int mask=r.u8();require((mask&~63)==0,"Equipment slot mask");Map<EquipmentSlot,Integer> slots=new EnumMap<>(EquipmentSlot.class);for(EquipmentSlot slot:EquipmentSlot.values())if((mask&(1<<slot.id()))!=0){int ref=r.v32();require(ref<=65535,"Equipment reference");slots.put(slot,ref);}return Map.copyOf(slots);}
    private static void animation(W w,Animation a)throws EprjException{
        w.en(a.channel());w.v64(a.startTimeUs());w.v64(a.durationUs());range(a.phase(),0,1);w.f32(a.phase());w.en(a.hand());int aux=(a.amplitude()!=null?1:0)|(a.walkPhase()!=null?2:0)|(a.remainingUseUs()!=null?4:0)|(a.action()!=null?8:0);require((a.channel()==AnimationChannel.WALK||(aux&3)==0)&&(a.channel()==AnimationChannel.USE_ITEM||(aux&12)==0),"Animation channel/aux mismatch");w.v32(aux);
        if(a.amplitude()!=null){range(a.amplitude(),0,64);w.f32(a.amplitude());}if(a.walkPhase()!=null){range(a.walkPhase(),0,1);w.f32(a.walkPhase());}if(a.remainingUseUs()!=null)w.v64(a.remainingUseUs());if(a.action()!=null)w.en(a.action());
    }
    private static Animation animation(R r)throws EprjException{AnimationChannel channel=r.en(AnimationChannel.class);long start=r.v64(),duration=r.v64();float phase=r.f32();Hand hand=r.en(Hand.class);int aux=r.v32();require((aux&~15)==0,"Unknown animation aux");Animation a=new Animation(channel,start,duration,phase,hand,(aux&1)!=0?r.f32():null,(aux&2)!=0?r.f32():null,(aux&4)!=0?r.v64():null,(aux&8)!=0?r.en(UseAnimation.class):null);W validation=new W();animation(validation,a);return a;}
    private static void absolute(W w,AbsolutePose p)throws EprjException{w.f64(p.x());w.f64(p.y());w.f64(p.z());angle(w,new Rotation(p.yaw(),p.pitch()));w.u16(p.bodyYaw());w.u16(p.headYaw());}
    private static AbsolutePose absolute(R r)throws EprjException{return new AbsolutePose(r.f64(),r.f64(),r.f64(),r.u16(),r.i16(),r.u16(),r.u16());}
    private static void entity(W w,Event e)throws EprjException{
        if(e instanceof EntitySpawn s){w.u8(1);spawn(w,s);}else if(e instanceof EntitySample s){w.u8(2);track(w,s.track());fields(w,s.fields(),false);}else if(e instanceof EntityAppearance a){w.u8(3);track(w,a.track());appearance(w,a.equipment());}else if(e instanceof EntityAnimation a){w.u8(4);track(w,a.track());animation(w,a.animation());}else if(e instanceof EntityTeleport t){w.u8(5);track(w,t.track());absolute(w,t.pose());}else if(e instanceof EntityDespawn d){w.u8(6);track(w,d.track());w.en(d.reason());}else throw new EprjException("EVENT_CLASS","Unknown entity event");
    }
    private static Event entity(R r)throws EprjException{int op=r.u8();if(op==1)return spawn(r);TrackRef track=track(r);return switch(op){case 2->new EntitySample(track,fields(r,false));case 3->new EntityAppearance(track,appearance(r));case 4->new EntityAnimation(track,animation(r));case 5->new EntityTeleport(track,absolute(r));case 6->new EntityDespawn(track,r.en(Reason.class));default->throw new EprjException("OPCODE","Unknown entity opcode");};}
    private static void combat(W w,CombatEvent c)throws EprjException{
        w.en(c.type());w.nullable(c.actor(),EprjEvents::track);w.nullable(c.target(),EprjEvents::track);
        int mask=(c.damageAmount()!=null?1:0)|(c.health()!=null?2:0)|(c.maxHealth()!=null?4:0)|(c.absorption()!=null?8:0)|(c.ownCooldown()!=null?16:0)|(c.observedDistance()!=null?32:0)|(c.distanceFormula()!=null?64:0)|(c.hand()!=null?128:0);
        int allowed=switch(c.type()){case ATTACK_ATTEMPT->240;case SWING_OBSERVED->128;case DAMAGE_EVENT_OBSERVED->1;case SELF_HEALTH->14;case ABSORPTION_DELTA->8;case TOTEM_OBSERVED->10;default->0;};require((mask&~allowed)==0,"Combat value mask/type mismatch");require((c.observedDistance()==null)==(c.distanceFormula()==null),"Distance requires formula");w.v64(mask);
        if(c.damageAmount()!=null){require(c.damageAmount()>=0,"Negative damage");w.f32(c.damageAmount());}if(c.health()!=null){require(c.health()>=0,"Negative health");w.f32(c.health());}if(c.maxHealth()!=null){require(c.maxHealth()>0,"Nonpositive max health");w.f32(c.maxHealth());}if(c.absorption()!=null){require(c.type()==CombatType.ABSORPTION_DELTA||c.absorption()>=0,"Negative absorption");w.f32(c.absorption());}if(c.ownCooldown()!=null){range(c.ownCooldown(),0,1);w.f32(c.ownCooldown());}if(c.observedDistance()!=null){require(c.observedDistance()>=0,"Negative distance");w.f64(c.observedDistance());}if(c.distanceFormula()!=null)w.en(c.distanceFormula());if(c.hand()!=null)w.en(c.hand());w.en(c.provenance());w.en(c.quality());w.nullable(c.sourceEventSeq(),W::v64);
    }
    private static CombatEvent combat(R r)throws EprjException{CombatType type=r.en(CombatType.class);TrackRef actor=r.nullable(EprjEvents::track),target=r.nullable(EprjEvents::track);long mask=r.v64();require((mask&~255L)==0,"Combat value mask");return new CombatEvent(type,actor,target,(mask&1)!=0?r.f32():null,(mask&2)!=0?r.f32():null,(mask&4)!=0?r.f32():null,(mask&8)!=0?r.f32():null,(mask&16)!=0?r.f32():null,(mask&32)!=0?r.f64():null,(mask&64)!=0?r.en(DistanceFormula.class):null,(mask&128)!=0?r.en(Hand.class):null,r.en(Provenance.class),r.en(Quality.class),r.nullable(R::v64));}
    private static void visual(W w,VisualEvent v)throws EprjException{w.en(v.scope());switch(v.scope()){case TRACK->{require(v.section()==null&&v.epochId()==null,"Visual scope union");track(w,v.track());}case SECTION->{require(v.track()==null&&v.epochId()==null,"Visual scope union");sectionRef(w,v.section());}case EPOCH->{require(v.track()==null&&v.section()==null&&v.epochId()!=null,"Visual scope union");positive(v.epochId(),"visual epoch");w.v64(v.epochId());}}EprjPayload.writeAttachment(w,v.attachment());}
    private static VisualEvent visual(R r)throws EprjException{VisualScope scope=r.en(VisualScope.class);TrackRef track=null;SectionRef section=null;Long epoch=null;switch(scope){case TRACK->track=track(r);case SECTION->section=sectionRef(r);case EPOCH->epoch=r.v64();}return new VisualEvent(scope,track,section,epoch,EprjPayload.readAttachment(r));}
    private static void match(W w,MatchRoundEvent m)throws EprjException{
        w.en(m.signal());w.uuid(m.matchId());w.nullable(m.roundId(),(o,id)->{positive(id,"round id");o.v64(id);});w.nullable(m.epochId(),(o,id)->{positive(id,"epoch id");o.v64(id);});w.str(m.profileId(),256);w.v32(m.profileVersion());w.str(m.ruleId(),256);w.en(m.source());range(m.confidence(),0,1);w.f32(m.confidence());w.list(m.participants(),16,(o,p)->{require(p.uuid()!=null||p.track()!=null,"Participant needs UUID or track");o.nullable(p.uuid(),W::uuid);o.nullable(p.track(),EprjEvents::track);o.nullable(p.displayName(),(out,s)->out.str(s,128));});w.en(m.outcome());w.en(m.reason());
    }
    private static MatchRoundEvent match(R r)throws EprjException{return new MatchRoundEvent(r.en(MatchSignal.class),r.uuid(),r.nullable(R::v64),r.nullable(R::v64),r.str(256),r.v32(),r.str(256),r.en(SignalSource.class),r.f32(),r.list(16,3,in->new Participant(in.nullable(R::uuid),in.nullable(EprjEvents::track),in.nullable(s->s.str(128)))),r.en(Outcome.class),r.en(Reason.class));}
    private static void gap(W w,GapEvent g)throws EprjException{w.en(g.scope());switch(g.scope()){case ALL->require(g.epochId()==null&&g.section()==null&&g.track()==null,"Gap ALL union");case EPOCH->{require(g.epochId()!=null&&g.section()==null&&g.track()==null,"Gap epoch union");positive(g.epochId(),"gap epoch");w.v64(g.epochId());}case SECTION->{require(g.epochId()==null&&g.track()==null,"Gap section union");sectionRef(w,g.section());}case TRACK->{require(g.epochId()==null&&g.section()==null,"Gap track union");track(w,g.track());}}interval(g.startUs(),g.endUs());w.v64(g.startUs());w.nullable(g.endUs(),W::v64);if(g.firstMissingSeq()!=null&&g.lastMissingSeq()!=null)require(g.lastMissingSeq()>=g.firstMissingSeq(),"Gap sequence interval");w.nullable(g.firstMissingSeq(),W::v64);w.nullable(g.lastMissingSeq(),W::v64);w.en(g.reason());w.en(g.quality());}
    private static GapEvent gap(R r)throws EprjException{GapScope scope=r.en(GapScope.class);Long epoch=null;SectionRef section=null;TrackRef track=null;switch(scope){case ALL->{}case EPOCH->epoch=r.v64();case SECTION->section=sectionRef(r);case TRACK->track=track(r);}return new GapEvent(scope,epoch,section,track,r.v64(),r.nullable(R::v64),r.nullable(R::v64),r.nullable(R::v64),r.en(Reason.class),r.en(Quality.class));}
    private static void stamp(W w,Stamp s)throws EprjException{w.v64(s.timeUs());w.v64(s.eventSeq());w.v64(s.clientTickSeq());}
    private static Stamp stamp(R r)throws EprjException{return new Stamp(r.v64(),r.v64(),r.v64());}
    static void checkpoint(W w,Checkpoint c)throws EprjException{
        stamp(w,c.stamp());epoch(w,c.currentEpoch());w.nullable(c.roundId(),W::v64);w.list(c.sections(),512,EprjEvents::section);
        w.list(c.entities(),256,(out,e)->{spawn(out,e.spawn());fields(out,e.fields(),false);appearance(out,e.equipment());Set<AnimationChannel> channels=new HashSet<>();for(Animation a:e.animations())require(channels.add(a.channel()),"Duplicate checkpoint animation channel");out.list(e.animations(),5,EprjEvents::animation);out.nullable(e.absolutePose(),EprjEvents::absolute);out.v64(e.teleportEventSeq());stamp(out,e.lastStamp());});
        w.list(c.activeBoundaries(),128,EprjEvents::match);w.list(c.activeVisuals(),256,EprjEvents::visual);w.list(c.gaps(),1024,EprjEvents::gap);
    }
    static Checkpoint checkpoint(R r)throws EprjException{
        Stamp stamp=stamp(r);EpochBegin epoch=epoch(r);Long round=r.nullable(R::v64);List<SectionState> sections=r.list(512,13,EprjEvents::section);
        List<EntityState> entities=r.list(256,15,in->{in.charge(1024);return new EntityState(spawn(in),fields(in,false),appearance(in),in.list(5,9,EprjEvents::animation),in.nullable(EprjEvents::absolute),in.v64(),stamp(in));});
        Checkpoint c=new Checkpoint(stamp,epoch,round,sections,entities,r.list(128,23,EprjEvents::match),r.list(256,5,EprjEvents::visual),r.list(1024,7,EprjEvents::gap));W validation=new W();checkpoint(validation,c);return c;
    }
    private static void range(double value,double min,double max)throws EprjException{finite(value);require(value>=min&&value<=max,"Value outside supported bounds");}
}
