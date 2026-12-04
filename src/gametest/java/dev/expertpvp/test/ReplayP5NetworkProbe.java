package dev.expertpvp.test;

import jdk.jfr.Recording;
import jdk.jfr.consumer.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static dev.expertpvp.test.ReplayP4Evidence.check;

/** Test-only loopback listener and JFR observer. No production network hook or suppression exists. */
public final class ReplayP5NetworkProbe implements AutoCloseable {
    private final Path output;private final Recording recording;private final ServerSocket listener;private final Thread server;
    private final List<String> requests=Collections.synchronizedList(new ArrayList<>());private volatile Throwable serverFailure;private boolean finished;
    private final java.util.concurrent.atomic.AtomicInteger acceptedConnections=new java.util.concurrent.atomic.AtomicInteger();
    public ReplayP5NetworkProbe(Path directory)throws Exception{
        Files.createDirectories(directory);output=directory.resolve("network-sockets.jfr");
        var openedListener=new ServerSocket();Recording openedRecording=null;Thread openedThread=null;
        try{
            openedListener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0));openedListener.setSoTimeout(500);
            openedRecording=new Recording();openedRecording.setName("ExpertPvP P5 controlled privacy/network proof");openedRecording.setMaxSize(64L*1024*1024);openedRecording.setToDisk(true);
            openedRecording.enable("jdk.SocketRead").withThreshold(Duration.ZERO).withStackTrace();openedRecording.enable("jdk.SocketWrite").withThreshold(Duration.ZERO).withStackTrace();openedRecording.start();
            listener=openedListener;recording=openedRecording;server=new Thread(this::serve,"ExpertPvP-P5-test-only-loopback-trap");openedThread=server;server.setDaemon(true);server.start();
        }catch(Throwable failure){
            try{openedListener.close();}catch(Throwable close){failure.addSuppressed(close);}if(openedRecording!=null)try{openedRecording.close();}catch(Throwable close){failure.addSuppressed(close);}if(openedThread!=null)try{openedThread.join(4000);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();failure.addSuppressed(interrupted);}
            if(failure instanceof Exception exception)throw exception;throw (Error)failure;
        }
    }
    public String url(String path){if(!path.matches("[a-z0-9-]+"))throw new IllegalArgumentException("Fixture URL path");return "http://127.0.0.1:"+listener.getLocalPort()+"/"+path;}
    private void serve(){while(!listener.isClosed())try(var socket=listener.accept()){
        if(acceptedConnections.incrementAndGet()>64)throw new IOException("Trap connection cap");
        socket.setSoTimeout(3000);var input=socket.getInputStream();var request=new ByteArrayOutputStream();int previous=0,tail=0;
        while(request.size()<8192){int next=input.read();if(next<0)break;request.write(next);tail=(tail<<8)|next;if(tail==0x0d0a0d0a)break;previous=next;}
        String first=request.toString(StandardCharsets.US_ASCII).split("\\r?\\n",2)[0];synchronized(requests){if(requests.size()>=64)throw new IOException("Trap request cap");requests.add(first);}
        var output=socket.getOutputStream();output.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK".getBytes(StandardCharsets.US_ASCII));output.flush();
    }catch(SocketTimeoutException idle){/* A bounded accept timeout permits close without an interrupt race. */}catch(Throwable failure){if(!listener.isClosed())serverFailure=failure;}}
    /** Deliberate positive request belongs entirely to this test class, never to production attribution. */
    public void positiveControl()throws Exception{
        URLConnection connection=URI.create(url("positive-control")).toURL().openConnection();connection.setConnectTimeout(3000);connection.setReadTimeout(3000);connection.setUseCaches(false);
        try(var input=connection.getInputStream()){check(Arrays.equals("OK".getBytes(StandardCharsets.US_ASCII),input.readAllBytes()),"Loopback positive response absent");}
        check(requests.size()==1&&requests.getFirst().contains("/positive-control"),"Loopback positive request was not observed");
    }
    public Map<String,Object> stopAndInspect()throws Exception{
        if(finished)throw new IllegalStateException("JFR evidence already finalized");finished=true;recording.stop();recording.dump(output);
        var events=new ArrayList<Map<String,Object>>();var attributed=new ArrayList<Map<String,Object>>();var unexpectedTests=new ArrayList<Map<String,Object>>();int count=0,positive=0,productionCount=0,unexpectedTestCount=0;
        try(var file=new RecordingFile(output)){while(file.hasMoreEvents()){
            RecordedEvent event=file.readEvent();String type=event.getEventType().getName();if(!type.equals("jdk.SocketRead")&&!type.equals("jdk.SocketWrite"))continue;count++;
            var stack=new ArrayList<String>();boolean own=false,test=false,trapListener=false,otherTest=false;if(event.getStackTrace()!=null)for(var frame:event.getStackTrace().getFrames()){
                String name=frame.getMethod().getType().getName(),methodName=frame.getMethod().getName(),method=name+"."+methodName;if(stack.size()<96)stack.add(method);
                boolean exactProbe=name.equals(ReplayP5NetworkProbe.class.getName());test|=exactProbe&&methodName.equals("positiveControl");trapListener|=exactProbe&&methodName.equals("serve");
                own|=name.startsWith("dev.expertpvp.")&&!name.startsWith("dev.expertpvp.test.");otherTest|=name.startsWith("dev.expertpvp.test.")&&!exactProbe;
            }
            int port=event.hasField("port")?event.getInt("port"):-1;boolean allowedControl=test&&port==listener.getLocalPort();if(allowedControl)positive++;
            var row=new LinkedHashMap<String,Object>();row.put("type",type);row.put("port",port);row.put("start",event.getStartTime().toString());row.put("productionExpertPvPFrame",own);row.put("testPositiveControlFrame",test);row.put("allowedExactPositiveControl",allowedControl);row.put("exactTrapListenerFrame",trapListener);row.put("otherExpertPvPTestFrame",otherTest);row.put("stack",stack);
            if(events.size()<512)events.add(row);if(own){productionCount++;if(attributed.size()<512)attributed.add(row);}if(otherTest&&!allowedControl&&!trapListener){unexpectedTestCount++;if(unexpectedTests.size()<512)unexpectedTests.add(row);}
        }}
        check(serverFailure==null,"Loopback listener failed: "+serverFailure);check(positive>0,"JFR did not capture the known positive loopback socket; zero cannot be claimed");check(acceptedConnections.get()==1,"A connection without complete HTTP headers reached the URL trap: "+acceptedConnections);check(requests.size()==1,"An imported/manual URL trap was fetched: "+requests);check(productionCount==0,"Production ExpertPvP frame originated socket IO: "+attributed);check(unexpectedTestCount==0,"Unexpected test-origin socket IO outside the exact positive-control/listener stack: "+unexpectedTests);
        var result=new LinkedHashMap<String,Object>();result.put("jfr",output.getFileName().toString());result.put("jfrBytes",Files.size(output));result.put("jfrSha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(output))));result.put("socketEvents",count);result.put("positiveControlSocketEvents",positive);result.put("acceptedConnections",acceptedConnections.get());result.put("trapRequests",List.copyOf(requests));result.put("productionAttributedEventCount",productionCount);result.put("productionAttributedEvents",attributed);result.put("unexpectedTestOriginEventCount",unexpectedTestCount);result.put("unexpectedTestOriginEvents",unexpectedTests);result.put("sampledSocketStacks",events);result.put("scope","JFR jdk.SocketRead/Write with exact ReplayP5NetworkProbe.positiveControl stack and matching loopback port, plus exact probe listener stack. Production frames are never excluded by positive-control attribution. Ordinary Minecraft/dependency activity without ExpertPvP frames is not attributed; this is not a blanket network certificate.");return result;
    }
    @Override public void close()throws Exception{
        Exception first=null;try{listener.close();}catch(Exception failure){first=failure;}
        try{server.join(4000);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();if(first==null)first=interrupted;else first.addSuppressed(interrupted);}
        if(!finished)try{recording.stop();recording.dump(output);finished=true;}catch(Exception failure){if(first==null)first=failure;else first.addSuppressed(failure);}
        try{recording.close();}catch(Exception failure){if(first==null)first=failure;else first.addSuppressed(failure);}
        if(first!=null)throw first;check(!server.isAlive(),"Loopback fixture thread did not retire");
    }
}
