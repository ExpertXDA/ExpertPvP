package dev.expertpvp.music.bridge;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Owns the media helper process and its input, output and shutdown threads. */
public final class MusicBridgeSupervisor implements AutoCloseable {
    @FunctionalInterface public interface ProcessLauncher {Launch start(List<String> command)throws IOException;}
    public record Launch(Process process,AutoCloseable executableGuard){public Launch{Objects.requireNonNull(process);Objects.requireNonNull(executableGuard);}}
    public record Limits(int lineBytes,int pendingRequests,int queuedBytes,int inboundMessages,int events,long startupMillis,long responseMillis,long gracefulMillis,long killMillis){
        public static final Limits DEFAULT=new Limits(524288,16,1048576,8,32,5000,3000,200,1000);
        public Limits{if(lineBytes<256||lineBytes>524288||pendingRequests<1||pendingRequests>32||queuedBytes<lineBytes||queuedBytes>1048576||inboundMessages<4||inboundMessages>128||events<1||events>64||startupMillis<50||responseMillis<50||gracefulMillis<0||killMillis<100||startupMillis>30000||responseMillis>30000||gracefulMillis>1000||killMillis>5000)throw new IllegalArgumentException("LIMITS");}
    }
    public record Outcome(String status,Map<String,Object> envelope){public boolean successful(){return status.equals("REPLIED")&&Boolean.TRUE.equals(envelope.get("ok"));}}
    public static final class Ticket {
        public final String id;public final long processGeneration;
        private final AtomicReference<Outcome> result=new AtomicReference<>();
        private Ticket(String id,long generation){this.id=id;this.processGeneration=generation;}
        public Optional<Outcome> poll(){return Optional.ofNullable(result.get());}
        public boolean cancel(){return finish("CANCELLED",Map.of());}
        private boolean finish(String status,Map<String,Object> value){return result.compareAndSet(null,new Outcome(status,value));}
    }
    public record Diagnostics(String state,long generation,long childPid,boolean childAlive,int ownedThreads,int pendingRequests,int queuedBytes,int queuedEvents,int queuedInboundMessages,long staleReplies,long stderrBytes,String lastError){}
    private record Selection(String id,long incarnation,long version){}
    private record Pending(Ticket ticket,long deadline,long selectionVersion,long metadataRevision,boolean sessionScoped){}
    private record Incoming(Map<String,Object> value,String failure){}
    private record Outgoing(byte[] line,Ticket ticket){}
    private final List<String> command;private final Limits limits;private final boolean controlsAllowed;private final ProcessLauncher launcher;
    private long nextGeneration;private boolean permanentlyClosed;private volatile Generation current;
    private static final AtomicLong IDS=new AtomicLong();
    private final class Generation {
        final long number;final Object lock=new Object();
        final ArrayBlockingQueue<Outgoing> writes=new ArrayBlockingQueue<>(limits.pendingRequests()+1);
        final ArrayBlockingQueue<Incoming> incoming=new ArrayBlockingQueue<>(limits.inboundMessages());
        final LinkedHashMap<String,Pending> pending=new LinkedHashMap<>();
        final LinkedHashMap<String,Map<String,Object>> events=new LinkedHashMap<>();
        final AtomicBoolean requestedStop=new AtomicBoolean();
        volatile Process process;volatile AutoCloseable executableGuard;volatile Thread owner,reader,writer,errors;volatile boolean ready,desired=true;
        volatile String error="";volatile long stale,stderrBytes;int queuedBytes;long metadataRevision;
        Selection selection=new Selection("",0,0);
        Generation(long number){this.number=number;}
        void fail(String reason){if(error.isEmpty())error=reason;requestedStop.set(true);Thread thread=owner;if(thread!=null)thread.interrupt();}
    }
    public MusicBridgeSupervisor(List<String> command){this(command,Limits.DEFAULT,false);}
    public MusicBridgeSupervisor(List<String> command,Limits limits,boolean controlsAllowed){
        this(command,limits,controlsAllowed,MusicBridgeSupervisor::launchPath);
    }
    public MusicBridgeSupervisor(List<String> command,Limits limits,boolean controlsAllowed,ProcessLauncher launcher){
        if(command==null||command.isEmpty()||command.size()>32||command.stream().anyMatch(s->s==null||s.length()>4096)||!Path.of(command.getFirst()).isAbsolute())throw new IllegalArgumentException("ABSOLUTE_TRUSTED_COMMAND_REQUIRED");
        this.command=List.copyOf(command);this.limits=Objects.requireNonNull(limits);this.controlsAllowed=controlsAllowed;this.launcher=Objects.requireNonNull(launcher);
    }
    private static Launch launchPath(List<String> command)throws IOException{if(!Files.isRegularFile(Path.of(command.getFirst())))throw new IOException("HELPER_MISSING");return new Launch(new ProcessBuilder(command).start(),()->{});}
    public synchronized void enable(){
        if(permanentlyClosed)throw new IllegalStateException("CLOSED");
        if(current!=null&&!released(current))throw new IllegalStateException("PREVIOUS_GENERATION_NOT_RETIRED");
        Generation generation=new Generation(++nextGeneration);
        generation.owner=thread("owner",generation,()->own(generation));current=generation;generation.owner.start();
    }
    public void disable(){Generation g=current;if(g!=null){g.desired=false;g.requestedStop.set(true);g.owner.interrupt();}}
    @Override public synchronized void close(){permanentlyClosed=true;disable();}
    public boolean ready(){Generation g=current;return g!=null&&g.ready&&!g.requestedStop.get();}
    public void selectSession(String id,long incarnation){
        if(id==null||!id.matches("[A-Za-z0-9_.:-]{1,64}")||incarnation<1||incarnation>9007199254740991L)throw new IllegalArgumentException("SESSION_HANDLE");
        Generation g=requireRunning();synchronized(g.lock){Selection before=g.selection;if(before.id.equals(id)&&before.incarnation==incarnation)return;g.selection=new Selection(id,incarnation,before.version+1);invalidate(g,"STALE_SELECTION");}
    }
    public Ticket request(String operation,Map<String,Object> arguments,boolean sessionScoped){
        Generation g=requireRunning();if(!Set.of("list","snapshot","watch","command").contains(operation))throw new IllegalArgumentException("OPERATION");
        Ticket ticket=new Ticket("g"+g.number+"-r"+IDS.incrementAndGet(),g.number);
        if(operation.equals("command")&&!controlsAllowed){ticket.finish("CONTROLS_DISABLED",Map.of());return ticket;}
        synchronized(g.lock){
            if(g.requestedStop.get()){ticket.finish("DISABLED",Map.of());return ticket;}
            g.pending.values().removeIf(row->row.ticket.poll().isPresent());
            if(g.pending.size()>=limits.pendingRequests()){ticket.finish("BUSY",Map.of());return ticket;}
            var body=new LinkedHashMap<String,Object>();body.put("v",1);body.put("id",ticket.id);body.put("op",operation);
            if(arguments.containsKey("v")||arguments.containsKey("id")||arguments.containsKey("op")||arguments.containsKey("session")||arguments.containsKey("generation"))throw new IllegalArgumentException("RESERVED_ENVELOPE_FIELD");
            body.putAll(arguments);if(sessionScoped){if(g.selection.id.isEmpty())throw new IllegalStateException("NO_SESSION_SELECTED");body.put("session",g.selection.id);body.put("generation",g.selection.incarnation);}
            byte[] line=(BoundedJson.write(body)+"\n").getBytes(StandardCharsets.UTF_8);
            if(line.length>limits.lineBytes()||line.length>limits.queuedBytes()-g.queuedBytes){ticket.finish("BUSY_BYTES",Map.of());return ticket;}
            g.pending.put(ticket.id,new Pending(ticket,System.nanoTime()+limits.responseMillis()*1_000_000,g.selection.version,g.metadataRevision,sessionScoped));g.queuedBytes+=line.length;
            if(!g.writes.offer(new Outgoing(line,ticket))){g.pending.remove(ticket.id);g.queuedBytes-=line.length;ticket.finish("BUSY",Map.of());}
            g.owner.interrupt();return ticket;
        }
    }
    public List<Map<String,Object>> pollEvents(){Generation g=current;if(g==null)return List.of();synchronized(g.lock){var values=List.copyOf(g.events.values());g.events.clear();return values;}}
    public Diagnostics diagnostics(){
        Generation g=current;if(g==null)return new Diagnostics("OFF",0,0,false,0,0,0,0,0,0,0,"");
        boolean child=g.process!=null&&g.process.isAlive();int threads=ownedThreads(g);
        synchronized(g.lock){String state=threads==0&&!child?g.desired&&!g.error.isEmpty()?"FAILED_CLEAN":"OFF":g.requestedStop.get()?"STOPPING":g.ready?"READY":"STARTING";return new Diagnostics(state,g.number,g.process==null?0:g.process.pid(),child,threads,g.pending.size(),g.queuedBytes,g.events.size(),g.incoming.size(),g.stale,g.stderrBytes,g.error);}
    }
    /** Test/CLI only. Never call from a Minecraft tick/render callback. */
    public boolean awaitStopped(Duration timeout)throws InterruptedException{Generation g=current;if(g==null)return true;long deadline=System.nanoTime()+timeout.toNanos();while(!released(g)&&System.nanoTime()<deadline){g.owner.join(Math.max(1,Math.min(20,TimeUnit.NANOSECONDS.toMillis(deadline-System.nanoTime()))));}return released(g);}
    private Generation requireRunning(){Generation g=current;if(g==null||!ready())throw new IllegalStateException("NOT_READY");return g;}
    private static int ownedThreads(Generation g){int count=0;for(Thread thread:new Thread[]{g.owner,g.reader,g.writer,g.errors})if(thread!=null&&thread.isAlive())count++;return count;}
    private static boolean released(Generation g){return ownedThreads(g)==0&&(g.process==null||!g.process.isAlive());}
    private Thread thread(String role,Generation g,Runnable task){return Thread.ofPlatform().daemon(true).name("expertmusic-bridge-"+role+"-"+g.number).unstarted(task);}
    private void invalidate(Generation g,String reason){for(Pending row:g.pending.values())if(row.sessionScoped)row.ticket.finish(reason,Map.of());}
    private void own(Generation g){
        long start=System.nanoTime();
        try{
            if(g.requestedStop.get())return;
            Launch launch=launcher.start(command);g.executableGuard=launch.executableGuard();g.process=launch.process();
            g.reader=thread("stdout",g,()->read(g));g.writer=thread("stdin",g,()->write(g));g.errors=thread("stderr",g,()->errors(g));
            g.reader.start();g.writer.start();g.errors.start();
            while(!g.requestedStop.get()){
                long now=System.nanoTime();if(!g.ready&&now-start>limits.startupMillis()*1_000_000)throw new IOException("STARTUP_TIMEOUT");
                long waitNanos=g.ready?Long.MAX_VALUE:Math.max(1,start+limits.startupMillis()*1_000_000-now);
                synchronized(g.lock){var it=g.pending.values().iterator();while(it.hasNext()){Pending pending=it.next();if(pending.ticket.poll().isPresent()){it.remove();continue;}if(now>=pending.deadline){pending.ticket.finish("TIMEOUT",Map.of());it.remove();}else waitNanos=Math.min(waitNanos,pending.deadline-now);}}
                Incoming incoming;try{incoming=waitNanos==Long.MAX_VALUE?g.incoming.take():g.incoming.poll(waitNanos,TimeUnit.NANOSECONDS);}catch(InterruptedException wake){continue;}
                if(incoming!=null){if(incoming.failure!=null)throw new IOException(incoming.failure);handle(g,incoming.value);}
            }
        }catch(Throwable failure){if(!g.requestedStop.get()||g.error.isEmpty()&&g.desired)g.error=failure.getClass().getSimpleName()+":"+failure.getMessage();}
        finally{retire(g);}
    }
    private void handle(Generation g,Map<String,Object> value)throws IOException{
        if(current!=g||g.requestedStop.get())return;
        if(!(value.get("v") instanceof Long version)||version!=1)throw new IOException("PROTOCOL_VERSION");
        if(value.get("event") instanceof String event){
            if(event.equals("ready")){if(g.ready)throw new IOException("DUPLICATE_READY");g.ready=true;return;}
            if(!g.ready)throw new IOException("EVENT_BEFORE_READY");
            String key=event+":"+Objects.toString(value.get("kind"),"")+":"+Objects.toString(value.get("session"),"");
            synchronized(g.lock){
                if(event.equals("dirty")){
                    if(!(value.get("kindMask") instanceof Long mask)||mask<1||mask>31)throw new IOException("DIRTY_MASK");
                    if((mask&15)!=0){g.metadataRevision++;invalidate(g,"STALE_METADATA");}
                    Map<String,Object> previous=g.events.get(key);
                    if(previous!=null&&previous.get("kindMask") instanceof Long earlier){var merged=new LinkedHashMap<>(value);merged.put("kindMask",earlier|mask);value=Collections.unmodifiableMap(merged);}
                }
                if(!g.events.containsKey(key)&&g.events.size()>=limits.events())throw new IOException("EVENT_KEYS_LIMIT");g.events.put(key,value);
            }return;
        }
        if(!(value.get("id") instanceof String id)||id.length()>96||!(value.get("ok") instanceof Boolean))throw new IOException("RESPONSE_ENVELOPE");
        synchronized(g.lock){Pending pending=g.pending.remove(id);if(pending==null){g.stale++;return;}if(pending.sessionScoped&&(pending.selectionVersion!=g.selection.version||pending.metadataRevision!=g.metadataRevision)){pending.ticket.finish("STALE_SELECTION",Map.of());g.stale++;return;}if(!pending.ticket.finish("REPLIED",value))g.stale++;}
    }
    private void read(Generation g){
        try(var source=new BufferedInputStream(g.process.getInputStream(),4096)){
            byte[] line=new byte[limits.lineBytes()];int length=0,next;
            while((next=source.read())!=-1){if(next=='\n'){int end=length>0&&line[length-1]=='\r'?length-1:length;String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(line,0,end)).toString();Map<String,Object> value=BoundedJson.object(text);if(!g.incoming.offer(new Incoming(value,null)))throw new IOException("INBOUND_LIMIT");length=0;}else{if(length==line.length)throw new IOException("LINE_LIMIT");line[length++]=(byte)next;}}
            if(!g.requestedStop.get())throw new IOException(length==0?"HELPER_EOF":"TRUNCATED_LINE");
        }catch(Throwable failure){if(!g.requestedStop.get())g.fail(failure.getClass().getSimpleName()+":"+failure.getMessage());}
        finally{if(g.requestedStop.get())g.incoming.clear();}
    }
    private void write(Generation g){
        try(var sink=g.process.getOutputStream()){
            while(true){Outgoing outgoing=g.writes.take();byte[] line=outgoing.line;synchronized(g.lock){g.queuedBytes=Math.max(0,g.queuedBytes-line.length);}if(outgoing.ticket!=null&&outgoing.ticket.poll().isPresent())continue;sink.write(line);sink.flush();if(g.requestedStop.get())return;}
        }catch(Throwable failure){if(!g.requestedStop.get())g.fail("STDIN:"+failure.getClass().getSimpleName());}
    }
    private void errors(Generation g){try(var source=g.process.getErrorStream()){byte[] chunk=new byte[4096];int n;while((n=source.read(chunk))!=-1)g.stderrBytes+=n;}catch(IOException ignored){} }
    private void retire(Generation g){
        Thread.interrupted();
        g.requestedStop.set(true);g.ready=false;
        synchronized(g.lock){for(Pending row:g.pending.values())row.ticket.finish(g.desired?"HELPER_FAILED":"DISABLED",Map.of());g.pending.clear();g.events.clear();g.writes.clear();g.queuedBytes=0;}
        Process process=g.process;
        if(process!=null){
            byte[] quit=("{\"v\":1,\"id\":\"quit\",\"op\":\"quit\"}\n").getBytes(StandardCharsets.UTF_8);g.writes.offer(new Outgoing(quit,null));
            try{if(!process.waitFor(limits.gracefulMillis(),TimeUnit.MILLISECONDS)){process.destroy();if(!process.waitFor(limits.killMillis(),TimeUnit.MILLISECONDS)){process.destroyForcibly();process.waitFor(limits.killMillis(),TimeUnit.MILLISECONDS);}}}catch(InterruptedException interrupted){Thread.interrupted();process.destroyForcibly();try{process.waitFor(limits.killMillis(),TimeUnit.MILLISECONDS);}catch(InterruptedException ignored){Thread.interrupted();}}
            // Destroy first: a helper not reading stdin must not strand a blocked writer/close on the caller.
            try{process.getOutputStream().close();}catch(IOException ignored){}try{process.getInputStream().close();}catch(IOException ignored){}try{process.getErrorStream().close();}catch(IOException ignored){}
        }
        for(Thread thread:new Thread[]{g.reader,g.writer,g.errors})if(thread!=null){thread.interrupt();try{thread.join(limits.killMillis());}catch(InterruptedException ignored){Thread.interrupted();}}
        AutoCloseable guard=g.executableGuard;if(guard!=null){try{guard.close();}catch(Exception failure){if(g.error.isEmpty())g.error="HELPER_GUARD_CLOSE:"+failure.getClass().getSimpleName();}finally{g.executableGuard=null;}}
        // Readers may enqueue during retirement; release parsed metadata only AFTER the clean join.
        if(g.reader==null||!g.reader.isAlive())g.incoming.clear();
        if(process!=null&&process.isAlive()||ownedThreads(g)>1)g.error="CLOSE_UNCERTAIN:"+g.error;
    }
}
