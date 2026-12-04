package dev.expertpvp.replay.storage;

import dev.expertpvp.replay.model.EprjModel.*;
import java.security.*;
import java.util.*;
import static dev.expertpvp.replay.storage.EprjBinary.*;

/** The independently frozen payload schema. Dispatch never loads a class from file data. */
final class EprjPayload {
    private EprjPayload(){}
    static byte[] encode(FrameType type,Payload payload,long base)throws EprjException{
        W w=new W();
        switch(type){
            case META -> {require(payload instanceof Meta,"META payload class");Meta meta=(Meta)payload;EprjMeta.validate(meta.json());w.str(meta.json(),65536);}
            case BLOCK_DICTIONARY -> {require(payload instanceof BlockDictionary,"Block dictionary payload");w.list(((BlockDictionary)payload).entries(),65535,EprjPayload::blockDefinition);}
            case ENTITY_TYPE_DICTIONARY -> {require(payload instanceof TypeDictionary,"Type dictionary payload");w.list(((TypeDictionary)payload).entries(),4096,EprjPayload::typeDefinition);}
            case EQUIPMENT_DICTIONARY -> {require(payload instanceof EquipmentDictionary,"Equipment dictionary payload");w.list(((EquipmentDictionary)payload).entries(),65535,(out,e)->{positive(e.id(),"equipment id");require(e.id()<=65535,"Equipment id cap");out.v32(e.id());W d=new W();equipment(d,e.descriptor());byte[] bytes=d.array();require(bytes.length<=16384,"Equipment descriptor cap");out.v32(bytes.length);out.bytes(bytes);});}
            case SECTION_PAGE -> {require(payload instanceof SectionPages,"Section page payload");w.list(((SectionPages)payload).pages(),64,(out,p)->{verifyPage(p);out.v64(p.pageId());pageBody(out,p);out.bytes(p.digest());});}
            case CHECKPOINT -> {require(payload instanceof Checkpoint,"Checkpoint payload");checkpoint(w,(Checkpoint)payload);}
            case FINAL_INDEX -> {require(payload instanceof FinalIndex,"Final index payload");FinalIndex index=(FinalIndex)payload;
                w.list(index.checkpoints(),8192,(out,p)->{out.v64(p.timeUs());out.v64(p.eventSeq());require(p.frameOffset()>=64,"Index offset");out.i64(p.frameOffset());out.v64(p.epochId());});
                w.list(index.rounds(),8192,(out,p)->{positive(p.roundId(),"round id");out.v64(p.roundId());out.v64(p.startUs());out.nullable(p.endUs(),W::v64);interval(p.startUs(),p.endUs());});
                w.list(index.epochs(),8192,(out,p)->{positive(p.epochId(),"epoch id");out.v64(p.epochId());out.v64(p.startUs());out.nullable(p.endUs(),W::v64);interval(p.startUs(),p.endUs());});}
            case FOOTER -> {require(payload instanceof Footer,"Footer payload");Footer f=(Footer)payload;w.v64(f.lastFrameSeq());w.nullable(f.lastEventSeq(),W::v64);w.v64(f.totalFrames());w.v64(f.totalEvents());require(f.totalFileBytes()>=64,"Footer byte count");w.i64(f.totalFileBytes());w.en(f.completionReason());require(f.prefixSha256()!=null&&f.prefixSha256().size()==32,"Footer digest");w.bytes(f.prefixSha256());}
            default -> {require(payload instanceof EventBatch&&((EventBatch)payload).type()==type,"Event batch type");List<TimedEvent> events=((EventBatch)payload).events();w.count(events.size(),8192);Stamp previous=null;
                for(TimedEvent e:events){require(e.stamp().timeUs()>=base&&e.stamp().eventSeq()>0,"Invalid event prefix");if(previous!=null)require(e.stamp().timeUs()>=previous.timeUs()&&e.stamp().eventSeq()>previous.eventSeq(),"Event ordering");w.v64(e.stamp().timeUs()-base);w.v64(e.stamp().eventSeq());w.v64(e.stamp().clientTickSeq());event(w,type,e.event());previous=e.stamp();}}
        }
        return w.array();
    }
    static Payload decode(FrameType type,byte[] bytes,long base)throws EprjException{return decode(type,bytes,base,null);}
    static Payload decode(FrameType type,byte[] bytes,long base,ByteBudget.Account account)throws EprjException{
        R r=new R(bytes,account);r.charge(128);Payload payload;
        switch(type){
            case META -> {String json=r.str(65536);r.charge(json.length()*16L);EprjMeta.validate(json);payload=new Meta(json);}
            case BLOCK_DICTIONARY -> payload=new BlockDictionary(r.list(65535,4,EprjPayload::blockDefinition));
            case ENTITY_TYPE_DICTIONARY -> payload=new TypeDictionary(r.list(4096,5,EprjPayload::typeDefinition));
            case EQUIPMENT_DICTIONARY -> payload=new EquipmentDictionary(r.list(65535,3,in->{in.charge(256);int id=in.v32();positive(id,"equipment id");require(id<=65535,"Equipment id cap");int length=in.v32();require(length<=16384,"Equipment descriptor cap");R descriptor=new R(in.bytes(length).array(),in.account);EquipmentDescriptor data=equipment(descriptor);descriptor.end();return new EquipmentDefinition(id,data);}));
            case SECTION_PAGE -> payload=new SectionPages(r.list(64,37,in->{long id=in.v64();SectionPage p=pageBody(in,id);Bytes digest=in.bytes(32);SectionPage result=withDigest(p,digest);verifyPage(result);return result;}));
            case CHECKPOINT -> payload=checkpoint(r);
            case FINAL_INDEX -> payload=new FinalIndex(r.list(8192,11,in->new CheckpointIndex(in.v64(),in.v64(),offset(in),in.v64())),
                r.list(8192,3,in->{long id=in.v64(),start=in.v64();Long end=in.nullable(R::v64);positive(id,"round id");interval(start,end);return new RoundRange(id,start,end);}),
                r.list(8192,3,in->{long id=in.v64(),start=in.v64();Long end=in.nullable(R::v64);positive(id,"epoch id");interval(start,end);return new EpochRange(id,start,end);}));
            case FOOTER -> {long seq=r.v64();Long event=r.nullable(R::v64);long frames=r.v64(),events=r.v64(),total=offset(r);Reason reason=r.en(Reason.class);payload=new Footer(seq,event,frames,events,total,reason,r.bytes(32));}
            default -> {int count=r.count(8192,4);List<TimedEvent> events=new ArrayList<>(count);Stamp previous=null;
                for(int i=0;i<count;i++){r.charge(128);long delta=r.v64();require(delta<=Long.MAX_VALUE-base,"Time addition overflow");Stamp stamp=new Stamp(base+delta,r.v64(),r.v64());require(stamp.eventSeq()>0,"Event sequence must be positive");if(previous!=null)require(stamp.timeUs()>=previous.timeUs()&&stamp.eventSeq()>previous.eventSeq(),"Event ordering");events.add(new TimedEvent(stamp,event(r,type)));previous=stamp;}payload=new EventBatch(type,events);}
        }
        r.end();return payload;
    }
    private static long offset(R r)throws EprjException{long n=r.i64();require(n>=64,"Invalid offset/size");return n;}
    private static void interval(long start,Long end)throws EprjException{require(start>=0&&(end==null||end>=start),"Invalid half-open interval");}
    private static void key(String key)throws EprjException{require(key!=null&&key.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")&&!key.contains(".."),"Invalid resource key");}
    private static void blockDefinition(W w,BlockDefinition b)throws EprjException{
        positive(b.id(),"block id");require(b.id()<=65535&&b.properties().size()<=64,"Block dictionary cap");key(b.key());
        if(b.id()==1)require(b.key().equals("minecraft:air")&&b.properties().isEmpty(),"Block id 1 must be known air");
        w.v32(b.id());w.str(b.key(),256);List<String> names=new ArrayList<>(b.properties().keySet());names.sort(EprjPayload::compareUtf8);w.count(names.size(),64);for(String name:names){w.str(name,128);w.str(b.properties().get(name),128);}
    }
    private static BlockDefinition blockDefinition(R r)throws EprjException{
        r.charge(128);int id=r.v32();positive(id,"block id");require(id<=65535,"Block dictionary cap");String key=r.str(256);key(key);int count=r.count(64,2);r.charge(count*64L);Map<String,String> props=new LinkedHashMap<>();String previous=null;
        for(int i=0;i<count;i++){String name=r.str(128),value=r.str(128);require(previous==null||compareUtf8(previous,name)<0,"Unsorted/duplicate property name");props.put(name,value);previous=name;}
        if(id==1)require(key.equals("minecraft:air")&&props.isEmpty(),"Block id 1 must be known air");return new BlockDefinition(id,key,props);
    }
    private static int compareUtf8(String a,String b){byte[] x=a.getBytes(java.nio.charset.StandardCharsets.UTF_8),y=b.getBytes(java.nio.charset.StandardCharsets.UTF_8);for(int i=0;i<Math.min(x.length,y.length);i++){int c=Integer.compare(x[i]&255,y[i]&255);if(c!=0)return c;}return Integer.compare(x.length,y.length);}
    private static void typeDefinition(W w,TypeDefinition t)throws EprjException{positive(t.id(),"type id");require(t.id()<=4096&&t.adapterVersion()>0&&(t.capabilityMask()&~127L)==0,"Type definition bounds");key(t.typeKey());key(t.adapterKey());w.v32(t.id());w.str(t.typeKey(),256);w.str(t.adapterKey(),256);w.v32(t.adapterVersion());w.v64(t.capabilityMask());}
    private static TypeDefinition typeDefinition(R r)throws EprjException{r.charge(128);TypeDefinition t=new TypeDefinition(r.v32(),r.str(256),r.str(256),r.v32(),r.v64());W validation=new W();typeDefinition(validation,t);return t;}
    private static void equipment(W w,EquipmentDescriptor d)throws EprjException{
        key(d.itemKey());require(d.count()>0,"Equipment count");w.v32(1);w.str(d.itemKey(),256);w.v32(d.count());int count=(d.damage()!=null?1:0)+(d.maxDamage()!=null?1:0)+(d.dyeRgb()!=null?1:0)+(d.trim()!=null?1:0)+(d.glint()!=null?1:0)+(d.itemModel()!=null?1:0)+(d.customModel()!=null?1:0);w.v32(count);
        if(d.damage()!=null){w.u8(1);w.v32(d.damage());}if(d.maxDamage()!=null){w.u8(2);w.v32(d.maxDamage());}if(d.dyeRgb()!=null){w.u8(3);require((d.dyeRgb()&0xFF000000)==0,"Dye RGB");w.i32(d.dyeRgb());}
        if(d.trim()!=null){w.u8(4);key(d.trim().materialKey());key(d.trim().patternKey());w.str(d.trim().materialKey(),256);w.str(d.trim().patternKey(),256);}if(d.glint()!=null){w.u8(5);w.bool(d.glint());}if(d.itemModel()!=null){w.u8(6);key(d.itemModel());w.str(d.itemModel(),256);}
        if(d.customModel()!=null){w.u8(7);CustomModel c=d.customModel();w.list(c.floats(),64,W::f32);w.list(c.flags(),64,W::bool);w.list(c.strings(),64,(o,s)->o.str(s,128));w.list(c.colors(),64,W::i32);}
    }
    private static EquipmentDescriptor equipment(R r)throws EprjException{
        require(r.v32()==1,"Unknown equipment schema");String item=r.str(256);key(item);int count=r.v32();require(count>0,"Equipment count");int components=r.count(7,2),previous=0;Integer damage=null,max=null,dye=null;Trim trim=null;Boolean glint=null;String model=null;CustomModel custom=null;
        for(int i=0;i<components;i++){int tag=r.u8();require(tag>previous,"Unsorted/duplicate component");previous=tag;switch(tag){case 1->damage=r.v32();case 2->max=r.v32();case 3->{dye=r.i32();require((dye&0xFF000000)==0,"Dye RGB");}case 4->{String m=r.str(256),p=r.str(256);key(m);key(p);trim=new Trim(m,p);}case 5->glint=r.bool();case 6->{model=r.str(256);key(model);}case 7->custom=new CustomModel(r.list(64,4,R::f32),r.list(64,1,R::bool),r.list(64,1,in->in.str(128)),r.list(64,4,R::i32));default->throw new EprjException("COMPONENT","Unknown equipment component");}}
        return new EquipmentDescriptor(item,count,damage,max,dye,trim,glint,model,custom);
    }
    static SectionPage pageWithDigest(SectionPage p)throws EprjException{positive(p.pageId(),"page id");W body=new W();pageBody(body,p);return withDigest(p,digest(body.array()));}
    static void verifyPage(SectionPage p)throws EprjException{positive(p.pageId(),"page id");require(p.digest()!=null&&p.digest().size()==32,"Page digest size");require(pageWithDigest(p).digest().equals(p.digest()),"Page SHA256 mismatch");}
    private static SectionPage withDigest(SectionPage p,Bytes digest){return new SectionPage(p.pageId(),p.palette(),p.bits(),p.packed(),p.knownMode(),p.knownMask(),p.blockLight(),p.skyLight(),p.biome(),p.attachments(),digest);}
    private static Bytes digest(byte[] bytes)throws EprjException{try{return new Bytes(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(NoSuchAlgorithmException ex){throw new EprjException("SHA256","SHA256 unavailable",ex);}}
    private static int bits(int count){return count<=1?0:32-Integer.numberOfLeadingZeros(count-1);}
    private static boolean present(Bytes bytes){return bytes!=null&&bytes.size()!=0;}
    private static void pageBody(W w,SectionPage p)throws EprjException{
        validateCells(p);w.list(p.palette(),4096,(o,id)->{require(id>=0&&id<=65535,"Palette state id");o.v32(id);});w.u8(p.bits());w.v32(p.packed().size());w.bytes(p.packed());w.en(p.knownMode());if(p.knownMode()==KnownMaskMode.BITSET)w.bytes(p.knownMask());
        int flags=(present(p.blockLight())?1:0)|(present(p.skyLight())?2:0)|(p.biome()!=null?4:0)|(!p.attachments().isEmpty()?8:0);w.u8(flags);
        if((flags&1)!=0){require(p.blockLight().size()==2048,"Block light length");w.bytes(p.blockLight());}if((flags&2)!=0){require(p.skyLight().size()==2048,"Sky light length");w.bytes(p.skyLight());}
        if(p.biome()!=null)biome(w,p.biome());if((flags&8)!=0)w.list(p.attachments(),16,EprjPayload::attachment);
    }
    private static SectionPage pageBody(R r,long id)throws EprjException{
        List<Integer> palette=r.list(4096,1,R::v32);int bits=r.u8(),length=r.v32();require(length<=6144,"Section packed cap");Bytes packed=r.bytes(length);KnownMaskMode mode=r.en(KnownMaskMode.class);Bytes known=mode==KnownMaskMode.BITSET?r.bytes(512):Bytes.EMPTY;
        int flags=r.u8();require((flags&~15)==0,"Page presence flags");Bytes block=(flags&1)!=0?r.bytes(2048):Bytes.EMPTY,sky=(flags&2)!=0?r.bytes(2048):Bytes.EMPTY;BiomeData biome=(flags&4)!=0?biome(r):null;List<VisualAttachment> attachments=(flags&8)!=0?r.list(16,4,EprjPayload::attachment):List.of();
        SectionPage p=new SectionPage(id,palette,bits,packed,mode,known,block,sky,biome,attachments,Bytes.EMPTY);validateCells(p);return p;
    }
    private static void validateCells(SectionPage p)throws EprjException{
        require(p.knownMode()!=null&&p.packed()!=null&&p.knownMask()!=null,"Missing page cells/mask");
        if(p.knownMode()==KnownMaskMode.EMPTY){require(p.palette().isEmpty()&&p.bits()==0&&p.packed().size()==0&&p.knownMask().size()==0,"EMPTY page cell encoding");return;}
        require(!p.palette().isEmpty()&&p.palette().size()<=4096&&p.bits()==bits(p.palette().size()),"Palette/bits mismatch");require(p.packed().size()==(4096*p.bits()+7)/8,"Packed section length");require(p.knownMask().size()==(p.knownMode()==KnownMaskMode.BITSET?512:0),"Known mask length");
        Set<Integer> unique=new HashSet<>(p.palette());require(unique.size()==p.palette().size(),"Duplicate palette entry");for(int value:p.palette())require(value>=0&&value<=65535,"Palette state id");
        for(int i=0;i<4096;i++){int pi=unpack(p.packed(),p.bits(),i);require(pi<p.palette().size(),"Palette index outside table");boolean known=p.knownMode()==KnownMaskMode.FULL||(p.knownMask().at(i>>>3)&(1<<(i&7)))!=0;require(known?(p.palette().get(pi)!=0):(p.palette().get(pi)==0),"Known mask disagrees with UNKNOWN/AIR");}
    }
    static int unpack(Bytes bytes,int bits,int index){if(bits==0)return 0;int offset=index*bits,result=0;for(int b=0;b<bits;b++)if((bytes.at((offset+b)>>>3)&(1<<((offset+b)&7)))!=0)result|=1<<b;return result;}
    private static void biome(W w,BiomeData biome)throws EprjException{require(!biome.palette().isEmpty()&&biome.palette().size()<=64&&biome.bits()==bits(biome.palette().size())&&biome.packed().size()==(64*biome.bits()+7)/8,"Biome palette/packing");w.list(biome.palette(),64,(o,k)->{key(k);o.str(k,256);});w.u8(biome.bits());w.v32(biome.packed().size());w.bytes(biome.packed());for(int i=0;i<64;i++)require(unpack(biome.packed(),biome.bits(),i)<biome.palette().size(),"Biome palette index");}
    private static BiomeData biome(R r)throws EprjException{List<String> palette=r.list(64,1,in->in.str(256));int bits=r.u8(),length=r.v32();require(length<=48,"Biome packed cap");BiomeData b=new BiomeData(palette,bits,r.bytes(length));W validation=new W();biome(validation,b);return b;}
    private static void attachment(W w,VisualAttachment a)throws EprjException{key(a.adapterKey());positive(a.adapterVersion(),"adapter version");w.str(a.adapterKey(),256);w.v32(a.adapterVersion());W payload=new W();visualData(payload,a);byte[] bytes=payload.array();require(bytes.length<=16384,"Visual payload cap");w.v32(bytes.length);w.bytes(bytes);}
    private static VisualAttachment attachment(R r)throws EprjException{r.charge(256);String key=r.str(256);key(key);int version=r.v32();positive(version,"adapter version");int length=r.v32();require(length<=16384,"Visual payload cap");R payload=new R(r.bytes(length).array(),r.account);VisualData data=visualData(payload,key,version);payload.end();return new VisualAttachment(key,version,data);}
    private static void visualData(W w,VisualAttachment a)throws EprjException{
        VisualData data=a.data();if(data instanceof OpaqueVisual opaque){require(a.adapterVersion()!=1||!Set.of("expertpvp:projectile","expertpvp:tnt","expertpvp:crystal","expertpvp:item").contains(a.adapterKey()),"Known visual adapter cannot bypass typed validation");w.bytes(opaque.bytes());return;}require(a.adapterVersion()==1,"Unsupported typed adapter version");
        switch(a.adapterKey()){
            case "expertpvp:projectile"->{require(data instanceof ProjectileVisual,"Projectile visual class");ProjectileVisual p=(ProjectileVisual)data;w.en(p.kind());w.nullable(p.descriptorId(),W::v32);w.u8((p.foil()?1:0)|(p.tipped()?2:0));w.nullable(p.shake(),(o,n)->{range(n,0,1024);o.f32(n);});}
            case "expertpvp:tnt"->{require(data instanceof TntVisual,"TNT visual class");TntVisual t=(TntVisual)data;w.nullable(t.fuseRemainingUs(),W::v64);w.nullable(t.blockStateId(),W::v32);}
            case "expertpvp:crystal"->{require(data instanceof CrystalVisual,"Crystal visual class");CrystalVisual c=(CrystalVisual)data;w.bool(c.showsBottom());w.nullable(c.beamOffset(),(o,v)->{range(v.x(),-4096,4096);range(v.y(),-4096,4096);range(v.z(),-4096,4096);o.f64(v.x());o.f64(v.y());o.f64(v.z());});w.nullable(c.rotationPhase(),(o,n)->{range(n,0,1);o.f32(n);});}
            case "expertpvp:item"->{require(data instanceof ItemVisual,"Item visual class");ItemVisual i=(ItemVisual)data;positive(i.descriptorId(),"item descriptor");positive(i.count(),"item count");require(i.renderedCopies()>=1&&i.renderedCopies()<=5,"Rendered item copies");range(i.bobOffset(),-2*Math.PI,2*Math.PI);range(i.spinPhase(),0,1);w.v32(i.descriptorId());w.v32(i.count());w.u8(i.renderedCopies());w.i32(i.seed());w.f32(i.bobOffset());w.f32(i.spinPhase());}
            default -> throw new EprjException("ADAPTER","Unknown typed visual adapter");
        }
    }
    private static VisualData visualData(R r,String key,int version)throws EprjException{
        if(version!=1||!Set.of("expertpvp:projectile","expertpvp:tnt","expertpvp:crystal","expertpvp:item").contains(key))return new OpaqueVisual(r.bytes(r.remaining()));
        VisualData data=switch(key){
            case "expertpvp:projectile"->{ProjectileKind kind=r.en(ProjectileKind.class);Integer descriptor=r.nullable(R::v32);int flags=r.u8();require((flags&~3)==0,"Projectile flags");yield new ProjectileVisual(kind,descriptor,(flags&1)!=0,(flags&2)!=0,r.nullable(R::f32));}
            case "expertpvp:tnt"->new TntVisual(r.nullable(R::v64),r.nullable(R::v32));
            case "expertpvp:crystal"->new CrystalVisual(r.bool(),r.nullable(in->new Vector3(in.f64(),in.f64(),in.f64())),r.nullable(R::f32));
            case "expertpvp:item"->new ItemVisual(r.v32(),r.v32(),r.u8(),r.i32(),r.f32(),r.f32());
            default->throw new EprjException("ADAPTER","Unknown adapter");};
        W check=new W();visualData(check,new VisualAttachment(key,version,data));return data;
    }
    private static void range(double value,double low,double high)throws EprjException{finite(value);require(value>=low&&value<=high,"Numeric value outside supported bounds");}

    private static void event(W w,FrameType type,Event event)throws EprjException{EprjEvents.write(w,type,event);}
    private static Event event(R r,FrameType type)throws EprjException{return EprjEvents.read(r,type);}
    private static void checkpoint(W w,Checkpoint checkpoint)throws EprjException{EprjEvents.checkpoint(w,checkpoint);}
    private static Checkpoint checkpoint(R r)throws EprjException{return EprjEvents.checkpoint(r);}
    static void writeAttachment(W w,VisualAttachment a)throws EprjException{attachment(w,a);}
    static VisualAttachment readAttachment(R r)throws EprjException{return attachment(r);}
}
