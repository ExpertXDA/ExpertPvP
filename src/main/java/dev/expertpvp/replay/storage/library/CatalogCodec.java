package dev.expertpvp.replay.storage.library;

import com.google.gson.*;
import com.google.gson.stream.*;
import dev.expertpvp.modules.MatchManifest;
import dev.expertpvp.replay.storage.fs.FileIdentity;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static dev.expertpvp.replay.storage.library.StorageModel.*;

/** Closed schema1 for own immutable catalog revisions. Caller admits decoded metadata before calling. */
public final class CatalogCodec {
    public static final int RECORDING_BYTES=32*1024,VIEW_BYTES=4*1024*1024;
    private static final Gson JSON=new GsonBuilder().serializeNulls().create();
    private CatalogCodec() { }
    public static byte[] encode(Recording value) { return encode("RECORDING",1,JSON.toJsonTree(value),RECORDING_BYTES); }
    public static byte[] encode(View value) { return encode("VIEW",2,JSON.toJsonTree(value),VIEW_BYTES); }
    private static byte[] encode(String kind,long schema,JsonElement body,int cap) {
        var root=new JsonObject();root.addProperty("schemaVersion",schema);root.addProperty("kind",kind);root.add("value",body);
        byte[] bytes=JSON.toJson(root).getBytes(StandardCharsets.UTF_8);if(bytes.length>cap)throw new IllegalArgumentException("CATALOG_SIZE_LIMIT");return bytes;
    }
    public static Recording recording(String text) {
        var decoded=envelope(text,"RECORDING",RECORDING_BYTES,1);var o=decoded.value();
        fields(o,"id","sourceRecordingId","revision","createdMillis","placement","publication","operation","saved","pinned","deleteRequested","reservedBytes","files","reason");
        var files=new EnumMap<Role,FileRef>(Role.class);var source=object(o.get("files"));
        if(source.size()>Role.values().length)throw new IllegalArgumentException("File role count");
        source.entrySet().forEach(entry->{
            Role role=Role.valueOf(entry.getKey());var file=object(entry.getValue());fields(file,"role","bytes","sha256","identity");
            var actual=identity(file.get("identity"));
            files.put(role,new FileRef(Role.valueOf(string(file.get("role"))),number(file.get("bytes")),string(file.get("sha256")),actual));
        });
        return new Recording(uuid(o.get("id")),uuid(o.get("sourceRecordingId")),number(o.get("revision")),number(o.get("createdMillis")),
            Placement.valueOf(string(o.get("placement"))),Publication.valueOf(string(o.get("publication"))),Operation.valueOf(string(o.get("operation"))),
            bool(o.get("saved")),bool(o.get("pinned")),bool(o.get("deleteRequested")),number(o.get("reservedBytes")),files,string(o.get("reason")));
    }
    public static View view(String text) {
        var decoded=envelope(text,"VIEW",VIEW_BYTES,1,2);var o=decoded.value();var companions=new ArrayList<CompanionFileRef>();
        if(decoded.schema()==1)fields(o,"id","revision","createdMillis","recordings","sourceMatches","grouping","reviewed","saved","pinned","deleteRequested","importNamespace","reason");
        else{
            fields(o,"id","revision","createdMillis","recordings","sourceMatches","grouping","reviewed","saved","pinned","deleteRequested","importNamespace","companions","reason");
            for(var value:array(o.get("companions"))){var file=object(value);fields(file,"leaf","bytes","sha256","identity");companions.add(new CompanionFileRef(string(file.get("leaf")),number(file.get("bytes")),string(file.get("sha256")),file.get("identity").isJsonNull()?null:identity(file.get("identity"))));}
        }
        return new View(uuid(o.get("id")),number(o.get("revision")),number(o.get("createdMillis")),uuids(o.get("recordings")),uuids(o.get("sourceMatches")),
            o.get("grouping").isJsonNull()?null:grouping(object(o.get("grouping"))),bool(o.get("reviewed")),bool(o.get("saved")),bool(o.get("pinned")),
            bool(o.get("deleteRequested")),o.get("importNamespace").isJsonNull()?null:uuid(o.get("importNamespace")),companions,string(o.get("reason")));
    }
    public static ViewSummary summarize(View view) {
        var grouping=view.grouping();return new ViewSummary(view.id(),view.revision(),view.createdMillis(),view.recordings().size(),view.sourceMatches().size(),
            grouping==null?0:grouping.rounds().size(),grouping==null||grouping.partial(),view.saved(),view.pinned(),view.deleteRequested(),view.importNamespace()!=null);
    }
    private static MatchManifest grouping(JsonObject o) {
        fields(o,"viewId","revision","operation","rounds","segments","partial","reason");var rounds=new ArrayList<MatchManifest.RoundRef>();
        for(var value:array(o.get("rounds"))){var r=object(value);fields(r,"sourceMatchId","roundId","startUs","endUs","outcome","profileId","profileVersion");
            rounds.add(new MatchManifest.RoundRef(uuid(r.get("sourceMatchId")),number(r.get("roundId")),number(r.get("startUs")),nullableNumber(r.get("endUs")),string(r.get("outcome")),string(r.get("profileId")),integer(r.get("profileVersion"))));}
        var segments=new ArrayList<MatchManifest.SegmentRef>();
        for(var value:array(o.get("segments"))){var s=object(value);fields(s,"recordingId","sourceMatchId","fileName","startUs","endUs","firstEventSeq","lastEventSeq","partial","reason");
            segments.add(new MatchManifest.SegmentRef(uuid(s.get("recordingId")),uuid(s.get("sourceMatchId")),string(s.get("fileName")),number(s.get("startUs")),number(s.get("endUs")),number(s.get("firstEventSeq")),number(s.get("lastEventSeq")),bool(s.get("partial")),string(s.get("reason"))));}
        return new MatchManifest(uuid(o.get("viewId")),number(o.get("revision")),string(o.get("operation")),rounds,segments,bool(o.get("partial")),string(o.get("reason")));
    }
    private record Decoded(long schema,JsonObject value){}
    private static Decoded envelope(String text,String kind,int cap,long...supported) {
        if(text==null||text.length()>cap||text.getBytes(StandardCharsets.UTF_8).length>cap)throw new IllegalArgumentException("CATALOG_SIZE_LIMIT");
        try(var reader=new JsonReader(new StringReader(text))){
            reader.setStrictness(Strictness.STRICT);var root=object(read(reader,0,new int[]{0}));
            if(reader.peek()!=JsonToken.END_DOCUMENT)throw new IllegalArgumentException("Trailing catalog data");
            fields(root,"schemaVersion","kind","value");long schema=number(root.get("schemaVersion"));boolean accepted=false;for(long candidate:supported)accepted|=schema==candidate;
            if(!accepted||!string(root.get("kind")).equals(kind))throw new IllegalArgumentException("Unsupported catalog schema/kind");return new Decoded(schema,object(root.get("value")));
        }catch(IOException|IllegalStateException failure){throw new IllegalArgumentException("Invalid catalog",failure);}
    }
    private static JsonElement read(JsonReader r,int depth,int[] nodes)throws IOException {
        if(depth>12||++nodes[0]>196608)throw new IllegalArgumentException("Catalog nesting/node limit");
        return switch(r.peek()) {
            case BEGIN_OBJECT->{r.beginObject();var o=new JsonObject();while(r.hasNext()){String name=r.nextName();if(name.length()>64||o.size()>=24||o.has(name))throw new IllegalArgumentException("Duplicate/oversized catalog field");o.add(name,read(r,depth+1,nodes));}r.endObject();yield o;}
            case BEGIN_ARRAY->{r.beginArray();var a=new JsonArray();while(r.hasNext()){if(a.size()>=8192)throw new IllegalArgumentException("Catalog array limit");a.add(read(r,depth+1,nodes));}r.endArray();yield a;}
            case STRING->{String value=r.nextString();if(value.length()>4096)throw new IllegalArgumentException("Catalog text limit");yield new JsonPrimitive(value);}
            case NUMBER->{String value=r.nextString();if(value.length()>19||!value.matches("0|[1-9][0-9]*"))throw new IllegalArgumentException("Invalid catalog counter");yield new JsonPrimitive(Long.parseLong(value));}
            case BOOLEAN->new JsonPrimitive(r.nextBoolean());
            case NULL->{r.nextNull();yield JsonNull.INSTANCE;}
            default->throw new IllegalArgumentException("Invalid catalog token");
        };
    }
    private static void fields(JsonObject o,String...names) { if(!o.keySet().equals(Set.of(names)))throw new IllegalArgumentException("Unknown/missing catalog fields"); }
    private static JsonObject object(JsonElement value) { if(value==null||!value.isJsonObject())throw new IllegalArgumentException("Expected catalog object");return value.getAsJsonObject(); }
    private static JsonArray array(JsonElement value) { if(value==null||!value.isJsonArray())throw new IllegalArgumentException("Expected catalog array");return value.getAsJsonArray(); }
    private static String string(JsonElement value) { if(value==null||!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isString())throw new IllegalArgumentException("Expected catalog text");return value.getAsString(); }
    private static boolean bool(JsonElement value) { if(value==null||!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isBoolean())throw new IllegalArgumentException("Expected catalog boolean");return value.getAsBoolean(); }
    private static long number(JsonElement value) { if(value==null||!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isNumber()||!value.getAsString().matches("0|[1-9][0-9]*"))throw new IllegalArgumentException("Expected catalog counter");return Long.parseLong(value.getAsString()); }
    private static int integer(JsonElement value) { return Math.toIntExact(number(value)); }
    private static FileIdentity identity(JsonElement value) { var identity=object(value);fields(identity,"volumeSerial","fileId","finalPath","size","sha256","links");return new FileIdentity(string(identity.get("volumeSerial")),string(identity.get("fileId")),string(identity.get("finalPath")),number(identity.get("size")),string(identity.get("sha256")),integer(identity.get("links"))); }
    private static Long nullableNumber(JsonElement value) { return value.isJsonNull()?null:number(value); }
    private static UUID uuid(JsonElement value) { String text=string(value);UUID id=UUID.fromString(text);if(!id.toString().equals(text))throw new IllegalArgumentException("Noncanonical catalog UUID");return id; }
    private static List<UUID> uuids(JsonElement value) { var source=array(value);if(source.size()>256)throw new IllegalArgumentException("Catalog source/recording reference limit");var result=new ArrayList<UUID>();for(var id:source)result.add(uuid(id));return result; }
}
