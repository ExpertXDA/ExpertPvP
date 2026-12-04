package dev.expertpvp.replay.storage.transport;

import com.google.gson.*;
import com.google.gson.stream.*;
import dev.expertpvp.analytics.AnalyticsModel.*;
import dev.expertpvp.replay.model.EprjModel.Bytes;
import dev.expertpvp.replay.model.EprjModel.OpaqueVisual;
import dev.expertpvp.replay.model.EprjModel.VisualAttachment;
import dev.expertpvp.replay.storage.EprjException;
import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/** Closed own combat_observation v1 projection. Unknown keys/kinds and all external schemas still fail closed. */
final class CombatObservationPrivacy {
    static final String KEY="expertpvp:combat_observation";private static final int MAX_BYTES=16384;
    private static final List<String> COMMON=List.of("schema","sourceId","quality","provenance","kind");
    private static final Set<String> UNION=Set.of("schema","sourceId","quality","provenance","kind","button","gameplay","milliseconds","participant","attemptEventSeq","actor","target","outcome","damage","critical","confirmed","entity","alive","resurrection","reason","enabled","roundId","actualRoundStartUs","boundary");
    private CombatObservationPrivacy(){}
    static VisualAttachment redact(VisualAttachment attachment)throws EprjException{
        try{
            require(KEY.equals(attachment.adapterKey())&&attachment.adapterVersion()==1&&attachment.data() instanceof OpaqueVisual,"Unsupported combat observation adapter/version/type");
            Bytes bytes=((OpaqueVisual)attachment.data()).bytes();require(bytes.size()<=MAX_BYTES,"Combat observation byte cap");
            String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.array())).toString();
            JsonObject root=parse(text);require(natural(root,"schema",false,false)==1,"Unknown combat observation schema");string(root,"sourceId",256);en(root,"quality",Quality.class);en(root,"provenance",Provenance.class);String kind=string(root,"kind",64);List<String> fields;
            switch(kind){
                case "PHYSICAL_CLICK"->{fields=List.of("button","gameplay");new PhysicalClick(en(root,"button",Button.class),bool(root,"gameplay",false));}
                case "PARTICIPANT_PING"->{fields=List.of("participant","milliseconds");long value=natural(root,"milliseconds",false,false);require(value<=Integer.MAX_VALUE,"Observed latency overflow");new ParticipantPing(uuid(root,"participant"),"",(int)value);}
                case "PING_SAMPLE"->{fields=List.of("milliseconds");long value=natural(root,"milliseconds",false,false);require(value<=Integer.MAX_VALUE,"Observed latency overflow");new PingSample((int)value);}
                case "HIT_EVIDENCE"->{fields=List.of("attemptEventSeq","actor","target","outcome","damage","critical");new HitEvidence(natural(root,"attemptEventSeq",true,true),uuid(root,"actor"),uuid(root,"target"),en(root,"outcome",HitOutcome.class),number(root,"damage"),bool(root,"critical",true));}
                case "CRITICAL_OBSERVED"->{fields=List.of("actor","target","confirmed");new CriticalObserved(uuid(root,"actor"),uuid(root,"target"),bool(root,"confirmed",false));}
                case "SPATIAL_BOUNDARY"->{fields=List.of("entity");new SpatialBoundary(uuid(root,"entity"));}
                case "SELF_LIFE"->{fields=List.of("alive","resurrection");new SelfLife(bool(root,"alive",false),bool(root,"resurrection",false));}
                case "ANALYTICS_COVERAGE_GAP"->{fields=List.of("reason");new CoverageGap(string(root,"reason",256));}
                case "ANALYTICS_COLLECTION_STATE"->{fields=List.of("enabled","roundId","actualRoundStartUs");new CollectionState(bool(root,"enabled",false),natural(root,"roundId",true,true),natural(root,"actualRoundStartUs",true,false));}
                case "ANALYTICS_BOUNDARY"->{fields=List.of("boundary","outcome","reason");new Boundary(en(root,"boundary",BoundaryKind.class),en(root,"outcome",Outcome.class),string(root,"reason",256));}
                default->throw rejected("Unknown combat observation kind");
            }
            var required=new HashSet<>(COMMON);required.addAll(fields);require(root.keySet().equals(required),"Unknown, missing or inappropriate combat observation fields");
            var redacted=new JsonObject();redacted.addProperty("schema",1);redacted.addProperty("sourceId","hidden");redacted.add("quality",root.get("quality"));redacted.add("provenance",root.get("provenance"));redacted.addProperty("kind",kind);
            for(String field:fields){if(field.equals("reason"))redacted.addProperty(field,"hidden");else redacted.add(field,root.get(field));}
            byte[] encoded=redacted.toString().getBytes(StandardCharsets.UTF_8);require(encoded.length<=MAX_BYTES,"Redacted observation byte cap");return new VisualAttachment(KEY,1,new OpaqueVisual(new Bytes(encoded)));
        }catch(EprjException failure){throw failure;}catch(IOException|IllegalArgumentException|IllegalStateException|NullPointerException failure){throw new EprjException("PRIVACY_UNSUPPORTED","Invalid closed combat observation v1",failure);}
    }
    private static JsonObject parse(String text)throws IOException{
        var root=new JsonObject();try(var reader=new JsonReader(new StringReader(text))){reader.setStrictness(Strictness.STRICT);reader.beginObject();int fields=0;
            while(reader.hasNext()){require(++fields<=UNION.size(),"Combat observation field cap");String name=reader.nextName();require(UNION.contains(name)&&!root.has(name),"Unknown or duplicate combat observation key");JsonElement value=switch(reader.peek()){
                case STRING->{String valueText=reader.nextString();require(valueText.length()<=256&&StandardCharsets.UTF_8.newEncoder().canEncode(valueText)&&valueText.getBytes(StandardCharsets.UTF_8).length<=256,"Combat observation string cap");yield new JsonPrimitive(valueText);}
                case NUMBER->{String numeric=reader.nextString();require(numeric.length()<=64,"Combat observation numeric token cap");if(Set.of("schema","milliseconds","attemptEventSeq","roundId","actualRoundStartUs").contains(name))require(numeric.matches("0|[1-9][0-9]{0,18}"),"Canonical natural integer required: "+name);yield JsonParser.parseString(numeric);}
                case BOOLEAN->new JsonPrimitive(reader.nextBoolean());case NULL->{reader.nextNull();yield JsonNull.INSTANCE;}
                default->throw rejected("Combat observations contain scalar fields only");};root.add(name,value);
            }reader.endObject();require(reader.peek()==JsonToken.END_DOCUMENT,"Trailing combat observation JSON");return root;
        }
    }
    private static JsonElement field(JsonObject root,String name)throws EprjException{require(root.has(name),"Missing combat observation field: "+name);return root.get(name);}
    private static String string(JsonObject root,String name,int cap)throws EprjException{var value=field(root,name);require(value.isJsonPrimitive()&&value.getAsJsonPrimitive().isString(),"Expected string: "+name);String result=value.getAsString();require(result.length()<=cap&&result.getBytes(StandardCharsets.UTF_8).length<=cap,"String cap: "+name);return result;}
    private static Boolean bool(JsonObject root,String name,boolean nullable)throws EprjException{var value=field(root,name);if(nullable&&value.isJsonNull())return null;require(value.isJsonPrimitive()&&value.getAsJsonPrimitive().isBoolean(),"Expected boolean: "+name);return value.getAsBoolean();}
    private static Long natural(JsonObject root,String name,boolean nullable,boolean positive)throws EprjException{var value=field(root,name);if(nullable&&value.isJsonNull())return null;require(value.isJsonPrimitive()&&value.getAsJsonPrimitive().isNumber(),"Expected integer: "+name);String token=value.getAsString();require(token.matches("0|[1-9][0-9]{0,18}"),"Canonical natural integer required: "+name);long number;try{number=Long.parseLong(token);}catch(NumberFormatException failure){throw rejected("Integer overflow: "+name);}require(!positive||number>0,"Positive event/round ID required: "+name);return number;}
    private static Double number(JsonObject root,String name)throws EprjException{var value=field(root,name);if(value.isJsonNull())return null;require(value.isJsonPrimitive()&&value.getAsJsonPrimitive().isNumber(),"Expected number: "+name);double result=value.getAsDouble();require(Double.isFinite(result)&&value.getAsBigDecimal().signum()>=0&&(result!=0||value.getAsBigDecimal().signum()==0),"Finite nonnegative observation scalar required: "+name);return result;}
    private static UUID uuid(JsonObject root,String name)throws EprjException{var value=field(root,name);if(value.isJsonNull())return null;String text=string(root,name,36);try{UUID parsed=UUID.fromString(text);require(parsed.toString().equals(text),"Canonical observation UUID required");return parsed;}catch(IllegalArgumentException failure){throw rejected("Invalid observation UUID");}}
    private static <T extends Enum<T>>T en(JsonObject root,String name,Class<T> type)throws EprjException{try{return Enum.valueOf(type,string(root,name,64));}catch(IllegalArgumentException failure){throw rejected("Unknown observation enum: "+name);}}
    private static void require(boolean condition,String message)throws EprjException{if(!condition)throw rejected(message);}
    private static EprjException rejected(String message){return new EprjException("PRIVACY_UNSUPPORTED",message);}
}
