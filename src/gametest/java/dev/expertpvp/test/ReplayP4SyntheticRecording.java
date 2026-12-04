package dev.expertpvp.test;

import dev.expertpvp.replay.capture.platform.NativeHumanoidAnimationV1;
import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import java.nio.file.*;
import java.util.*;

/** Independently authored QA history, not a capture of a real fight. Rendering/resources/server tests are real. */
public final class ReplayP4SyntheticRecording {
    public static final UUID RECORDING=new UUID(0x50345f5245434f52L,1),MATCH=new UUID(0x50345f4d41544348L,1);
    public static final UUID MISSING_RECORDING=new UUID(RECORDING.getMostSignificantBits(),2);
    public static final UUID LARGE_RECORDING=new UUID(RECORDING.getMostSignificantBits(),3);
    public static final UUID ALPHA=new UUID(0x50345f504c415945L,1),BETA=new UUID(0x50345f504c415945L,2);
    public static final SectionPos WEST=new SectionPos(-1,4,-1),EAST=new SectionPos(0,4,-1);
    public static final TrackRef A=new TrackRef(1,1),B=new TrackRef(2,1);
    public record Fixture(Path file,List<TimedEvent> primary,List<Stamp> roundStarts,Map<Long,Stamp> anchors) {
        public Fixture{primary=List.copyOf(primary);roundStarts=List.copyOf(roundStarts);anchors=Map.copyOf(anchors);}
    }
    private static final String META="{\"gameVersion\":\"1.21.11\",\"modVersion\":\"0.3.0-alpha.1\",\"formatFeatures\":[\"payload-schema-1\"],\"dictionaryVersion\":1,\"capturePolicy\":\"CLIENT_OBSERVED_BOUNDED\",\"privacyFlags\":{\"recordChat\":false,\"recordTokens\":false,\"recordHiddenInventories\":false,\"uploadTelemetry\":false},\"host\":\"qa-synthetic.invalid\"}";
    private long sequence=1,frame;
    private final List<TimedEvent> primary=new ArrayList<>();
    private final List<Stamp> rounds=new ArrayList<>();
    private final Map<Long,Stamp> anchors=new TreeMap<>();

    public static Fixture write(Path directory,boolean missingBlock)throws Exception{
        Files.createDirectories(directory);return new ReplayP4SyntheticRecording().build(directory,missingBlock);
    }
    /** Real bounded journal with32MiB of additional unreferenced, valid page data; no sparse-file trick. */
    public static Path writeLarge(Path directory,Fixture source)throws Exception{
        Path file=directory.resolve(LARGE_RECORDING+".eprj");long sequence=0;var random=new Random(0x50345f4c41524745L);
        try(var reader=new EprjJournalReader(source.file(),EprjLimits.DEFAULT);
            var writer=new EprjJournalWriter(file,new Header(LARGE_RECORDING,0,774,1),EprjLimits.DEFAULT)){
            for(int n=0;n<reader.frameCount();n++){var frame=reader.readFrame(n);if(frame.type()==FrameType.FINAL_INDEX||frame.type()==FrameType.FOOTER)continue;
                writer.append(new Frame(sequence++,frame.baseTimeUs(),frame.type(),frame.required(),frame.payload()));}
            for(int group=0;group<2048;group++){
                var pages=new ArrayList<SectionPage>();for(int n=0;n<4;n++){
                    byte[] packed=new byte[512],block=new byte[2048],sky=new byte[2048];random.nextBytes(packed);random.nextBytes(block);random.nextBytes(sky);
                    pages.add(EprjWire.pageWithDigest(new SectionPage(3L+group*4L+n,List.of(1,2),1,new Bytes(packed),KnownMaskMode.FULL,Bytes.EMPTY,new Bytes(block),new Bytes(sky),new BiomeData(List.of("minecraft:plains"),0,Bytes.EMPTY),List.of(),new Bytes(new byte[32]))));
                }writer.append(new Frame(sequence++,6_000_000,FrameType.SECTION_PAGE,true,new SectionPages(pages)));
            }writer.commit(Reason.MANUAL);
        }
        if(Files.size(file)<32L*1024*1024)throw new AssertionError("Large journal fixture unexpectedly compressed below32MiB");return file;
    }
    private TimedEvent event(long time,long tick,Event value){var result=new TimedEvent(new Stamp(time,sequence++,tick),value);primary.add(result);return result;}
    private void append(EprjJournalWriter writer,long time,FrameType type,Payload payload)throws Exception{writer.append(new Frame(frame++,time,type,true,payload));}
    private void events(EprjJournalWriter writer,long time,FrameType type,List<TimedEvent> events)throws Exception{if(!events.isEmpty())append(writer,time,type,new EventBatch(type,events));}
    private Fixture build(Path directory,boolean missing)throws Exception{
        UUID recording=missing?MISSING_RECORDING:RECORDING;Path file=directory.resolve(recording+".eprj");
        var blocks=new ArrayList<>(List.of(new BlockDefinition(1,"minecraft:air",Map.of()),new BlockDefinition(2,"minecraft:smooth_stone",Map.of()),
            new BlockDefinition(3,"minecraft:oak_stairs",Map.of("facing","north","half","bottom","shape","straight","waterlogged","false")),
            new BlockDefinition(4,"minecraft:glass",Map.of()),
            new BlockDefinition(5,"minecraft:oak_fence",Map.of("north","false","south","true","east","false","west","false","waterlogged","false")),
            new BlockDefinition(6,"minecraft:oak_leaves",Map.of("persistent","true","distance","1","waterlogged","false")),
            new BlockDefinition(7,"minecraft:water",Map.of("level","0")),new BlockDefinition(8,"minecraft:grass_block",Map.of("snowy","false")),
            new BlockDefinition(9,"minecraft:obsidian",Map.of()),new BlockDefinition(10,"minecraft:glowstone",Map.of()),
            new BlockDefinition(11,"minecraft:oak_fence",Map.of("north","true","south","false","east","false","west","false","waterlogged","false")),
            new BlockDefinition(12,"minecraft:tnt",Map.of("unstable","false"))));
        if(missing)blocks.add(new BlockDefinition(13,"expertpvp:p4_missing_block",Map.of()));
        var types=List.of(new TypeDefinition(1,"minecraft:player","expertpvp:player",1,63),new TypeDefinition(2,"minecraft:arrow","expertpvp:projectile",1,63),
            new TypeDefinition(3,"minecraft:trident","expertpvp:projectile",1,63),new TypeDefinition(4,"minecraft:tnt","expertpvp:tnt",1,63),
            new TypeDefinition(5,"minecraft:end_crystal","expertpvp:crystal",1,63),new TypeDefinition(6,"minecraft:item","expertpvp:item",1,63));
        var equipment=List.of(item(1,"minecraft:diamond_sword",true,null),item(2,"minecraft:shield",false,null),item(3,"minecraft:golden_axe",false,null),
            item(4,"minecraft:totem_of_undying",false,null),item(5,"minecraft:diamond_chestplate",false,null),item(6,"minecraft:trident",false,null),
            item(7,"minecraft:diamond_leggings",false,null),item(8,"minecraft:leather_helmet",false,0x55AAFF));
        SectionPage west=page(1,true,missing),east=page(2,false,false);
        try(var writer=new EprjJournalWriter(file,new Header(recording,0,774,1),EprjLimits.DEFAULT)){
            append(writer,0,FrameType.META,new Meta(META));append(writer,0,FrameType.BLOCK_DICTIONARY,new BlockDictionary(blocks));append(writer,0,FrameType.ENTITY_TYPE_DICTIONARY,new TypeDictionary(types));append(writer,0,FrameType.EQUIPMENT_DICTIONARY,new EquipmentDictionary(equipment));
            events(writer,0,FrameType.EPOCH_BEGIN,List.of(event(0,0,new EpochBegin(1,"minecraft:overworld",-16,64,-16,Reason.MANUAL,null))));
            append(writer,0,FrameType.SECTION_PAGE,new SectionPages(List.of(west,east)));
            var assignments=new ArrayList<TimedEvent>();
            for(int n=0;n<2;n++){long id=sequence;assignments.add(event(10_000,0,new SectionState(1,n==0?WEST:EAST,1,n+1,10_000,id,10_000,null,Coverage.KNOWN,Reason.MANUAL,0)));}
            events(writer,10_000,FrameType.SECTION_STATE,assignments);
            var births=new ArrayList<TimedEvent>();
            births.add(event(20_000,0,new EntitySpawn(A,1,1,101,ALPHA,player(0,false))));births.add(event(20_000,0,new EntitySpawn(B,1,1,102,BETA,player(0,true))));
            for(int n=3;n<=7;n++)births.add(event(20_000,0,new EntitySpawn(new TrackRef(n,1),n==3?2:n==4?3:n==5?4:n==6?5:6,1,100+n,null,typed(n,20_000))));
            births.add(event(20_000,0,new EntityAppearance(A,Map.of(EquipmentSlot.MAINHAND,1,EquipmentSlot.OFFHAND,2,EquipmentSlot.CHEST,5,EquipmentSlot.LEGS,7))));
            births.add(event(20_000,0,new EntityAppearance(B,Map.of(EquipmentSlot.MAINHAND,3,EquipmentSlot.OFFHAND,4,EquipmentSlot.HEAD,8))));
            for(TrackRef track:List.of(A,B))for(AnimationChannel channel:List.of(AnimationChannel.HURT,AnimationChannel.DEATH))births.add(event(20_000,0,new EntityAnimation(track,new Animation(channel,20_000,0,channel==AnimationChannel.HURT?1:0,Hand.NONE,null,null,null,null))));
            events(writer,20_000,FrameType.ENTITY_EVENTS,births);
            events(writer,20_000,FrameType.VISUAL_EVENTS,List.of(event(20_000,0,handedness(A,false)),event(20_000,0,handedness(B,true)),
                event(20_000,0,visual(new TrackRef(3,1),"expertpvp:projectile",new ProjectileVisual(ProjectileKind.ARROW,null,false,false,0f))),
                event(20_000,0,visual(new TrackRef(4,1),"expertpvp:projectile",new ProjectileVisual(ProjectileKind.TRIDENT,6,false,false,0f)))));
            for(int tick=1;tick<=120;tick++){
                long time=tick*50_000L;int round=tick<40?1:tick<80?2:3;
                var boundaries=new ArrayList<TimedEvent>();
                if(tick==1){boundaries.add(event(time,tick,boundary(MatchSignal.ACCEPTED,null,Outcome.UNKNOWN)));boundaries.add(event(time,tick,boundary(MatchSignal.MATCH_START,1L,Outcome.UNKNOWN)));var start=event(time,tick,boundary(MatchSignal.ROUND_START,1L,Outcome.UNKNOWN));rounds.add(start.stamp());boundaries.add(start);}
                if(tick==40||tick==80){long previous=tick==40?1:2;boundaries.add(event(time,tick,boundary(MatchSignal.ROUND_END,previous,Outcome.UNKNOWN)));var start=event(time,tick,boundary(MatchSignal.ROUND_START,previous+1,Outcome.UNKNOWN));rounds.add(start.stamp());boundaries.add(start);}
                events(writer,time,FrameType.MATCH_ROUND_EVENTS,boundaries);
                var updates=new ArrayList<TimedEvent>();updates.add(event(time,tick,new EntitySample(A,player(tick,false))));updates.add(event(time,tick,new EntitySample(B,player(tick,true))));
                for(TrackRef track:List.of(A,B)){
                    boolean beta=track.equals(B);float raw=tick*.6f+(beta?3.1415927f:0),phase=(float)((raw/(Math.PI*2))%1);
                    updates.add(event(time,tick,new EntityAnimation(track,new Animation(AnimationChannel.WALK,time,0,phase,Hand.NONE,beta?.55f:.8f,phase,null,null))));
                    updates.add(event(time,tick,new EntityAnimation(track,new Animation(AnimationChannel.SWING,time,0,(tick%6)/6f,beta?Hand.OFF:tick<80?Hand.MAIN:Hand.OFF,null,null,null,null))));
                    boolean using=!beta&&tick>=50&&tick<=55;
                    updates.add(event(time,tick,new EntityAnimation(track,new Animation(AnimationChannel.USE_ITEM,time,0,using?0:1,using?Hand.OFF:Hand.NONE,null,null,using?600_000L:0L,using?UseAnimation.BLOCK:UseAnimation.NONE))));
                }
                events(writer,time,FrameType.ENTITY_EVENTS,updates);
                var visuals=new ArrayList<TimedEvent>();
                visuals.add(event(time,tick,new VisualEvent(VisualScope.TRACK,A,null,null,NativeHumanoidAnimationV1.encode(time,tick,tick*.6f,.8f))));
                visuals.add(event(time,tick,new VisualEvent(VisualScope.TRACK,B,null,null,NativeHumanoidAnimationV1.encode(time,tick,tick*.6f+3.1415927f,.55f))));
                if(tick==80){visuals.add(event(time,tick,handedness(A,true)));visuals.add(event(time,tick,handedness(B,false)));}
                visuals.add(event(time,tick,visual(new TrackRef(5,1),"expertpvp:tnt",new TntVisual(3_000_000-time%3_000_000,12))));
                visuals.add(event(time,tick,visual(new TrackRef(6,1),"expertpvp:crystal",new CrystalVisual(true,new Vector3(2,3,2),(tick%80)/80f))));
                visuals.add(event(time,tick,visual(new TrackRef(7,1),"expertpvp:item",new ItemVisual(1,1,1,17,.4f,(tick%100)/100f))));
                events(writer,time,FrameType.VISUAL_EVENTS,visuals);
                if(tick==60||tick==100){boolean remove=tick==60;events(writer,time,FrameType.BLOCK_EVENTS,List.of(event(time,tick,new BlockChange(1,WEST,1,index(15,6,10),remove?2:1,remove?1:2,Provenance.USER_MARKER,null))));}
                if(tick==120)events(writer,time,FrameType.MATCH_ROUND_EVENTS,List.of(event(time,tick,boundary(MatchSignal.ROUND_END,3L,Outcome.UNKNOWN)),event(time,tick,boundary(MatchSignal.MATCH_END,3L,Outcome.UNKNOWN))));
                anchors.put(time,primary.getLast().stamp());
            }
            writer.commit(Reason.MANUAL);
        }
        return new Fixture(file,primary,rounds,anchors);
    }
    private static EquipmentDefinition item(int id,String key,boolean glint,Integer dye){return new EquipmentDefinition(id,new EquipmentDescriptor(key,1,null,null,dye,null,glint,null,null));}
    private static MatchRoundEvent boundary(MatchSignal signal,Long round,Outcome outcome){return new MatchRoundEvent(signal,MATCH,round,1L,"qa-synthetic-player",1,"literal-fixture",SignalSource.MANUAL,1,List.of(new Participant(ALPHA,A,"QA Alpha"),new Participant(BETA,B,"QA Beta")),outcome,Reason.MANUAL);}
    private static VisualEvent visual(TrackRef track,String adapter,VisualData data){return new VisualEvent(VisualScope.TRACK,track,null,null,new VisualAttachment(adapter,1,data));}
    private static VisualEvent handedness(TrackRef track,boolean left){return visual(track,"expertpvp:humanoid",new OpaqueVisual(new Bytes(new byte[]{1,(byte)(left?1:0)})));}
    public static int alphaXQ(int tick){int wave=tick<=60?tick:120-tick;return 9*4096+wave*64;}
    private static EntityFields player(int tick,boolean beta){
        int wave=tick<=60?tick:120-tick;Pose pose=tick>=40&&tick<80?(beta?Pose.FALL_FLYING:Pose.SWIMMING):(beta?Pose.CROUCHING:Pose.STANDING);
        return new EntityFields(new Position(beta?13*4096-wave*32:alphaXQ(tick),6*4096,11*4096),new Rotation(beta?38229:7282,beta?4369:-5461),new BodyHead(beta?38229:7282,beta?29127:18204),new Velocity(0,0,0),pose,0,new Bounds(-.3f,0,-.3f,.3f,pose==Pose.CROUCHING?1.5f:pose==Pose.SWIMMING||pose==Pose.FALL_FLYING?.6f:1.8f,.3f),1f,tick*50_000L,null,0L);
    }
    private static EntityFields typed(int track,long age){double x=track==3?-5:track==4?-3:track==5?-10:track==6?-8:-4,z=track<=4?-8:track==5?-9:track==6?-10:-10;return new EntityFields(new Position((int)((x+16)*4096),8*4096,(int)((z+16)*4096)),new Rotation(track*8192,-2184),new BodyHead(0,0),new Velocity(0,0,0),Pose.STANDING,0,new Bounds(-.25f,0,-.25f,.25f,.5f,.25f),1f,age,null,0L);}
    private static int index(int x,int y,int z){return x+16*z+256*y;}
    private static SectionPage page(long id,boolean west,boolean missing)throws Exception{
        int[] cells=new int[4096];Arrays.fill(cells,1);for(int x=0;x<16;x++)for(int z=0;z<16;z++)cells[index(x,5,z)]=2;
        if(west){cells[index(4,6,7)]=3;for(int x=7;x<=9;x++)for(int y=6;y<=8;y++)cells[index(x,y,4)]=4;cells[index(11,6,8)]=5;cells[index(11,6,9)]=11;cells[index(3,7,5)]=6;for(int x=3;x<=5;x++)for(int z=10;z<=12;z++)cells[index(x,6,z)]=7;cells[index(8,6,10)]=8;cells[index(2,6,2)]=10;cells[index(15,6,10)]=2;if(missing)cells[index(14,6,14)]=13;}
        else cells[index(0,6,10)]=2;
        List<Integer> palette=Arrays.stream(cells).distinct().sorted().boxed().toList();int bits=32-Integer.numberOfLeadingZeros(palette.size()-1);byte[] packed=new byte[(4096*bits+7)/8];
        for(int i=0;i<4096;i++){int local=palette.indexOf(cells[i]);for(int bit=0;bit<bits;bit++)if((local&(1<<bit))!=0){int at=i*bits+bit;packed[at>>>3]|=(byte)(1<<(at&7));}}
        byte[] block=new byte[2048],sky=new byte[2048];for(int i=0;i<4096;i++){int x=i&15,y=i>>>8,z=i>>>4&15;int light=Math.max(0,15-Math.abs(x-2)-Math.abs(y-6)-Math.abs(z-2));block[i>>>1]|=(byte)(light<<((i&1)*4));sky[i>>>1]|=(byte)((west&&x<8?4:15)<<((i&1)*4));}
        return EprjWire.pageWithDigest(new SectionPage(id,palette,bits,new Bytes(packed),KnownMaskMode.FULL,Bytes.EMPTY,new Bytes(block),new Bytes(sky),new BiomeData(List.of("minecraft:plains"),0,Bytes.EMPTY),List.of(),new Bytes(new byte[32])));
    }
}
