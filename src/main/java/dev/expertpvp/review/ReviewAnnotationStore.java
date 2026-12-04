package dev.expertpvp.review;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** Own bounded annotation directory. Only the lazy worker reads/writes files. */
public final class ReviewAnnotationStore implements AutoCloseable {
    private static final ConcurrentMap<Path,Integer> PENDING_WRITES=new ConcurrentHashMap<>();
    public static boolean writePending(Path exactFile){return PENDING_WRITES.getOrDefault(exactFile.toAbsolutePath().normalize(),0)>0;}
    @FunctionalInterface public interface FileHook {void beforeCommit(Path ownTarget)throws IOException;FileHook NONE=path->{};}
    private record Identity(Object key,Path real,FileTime created){}
    private record FileIdentity(Identity identity,long size,FileTime modified){}
    private final Path directory;private final Consumer<String> errors;private final FileHook hook;private final UUID sessionId=UUID.randomUUID();private ThreadPoolExecutor worker;private boolean closed;private volatile String lastError="";
    public ReviewAnnotationStore(Path directory,Consumer<String> errors){this(directory,errors,FileHook.NONE);}
    public ReviewAnnotationStore(Path directory,Consumer<String> errors,FileHook hook){this.directory=Objects.requireNonNull(directory).toAbsolutePath().normalize();this.errors=Objects.requireNonNull(errors);this.hook=Objects.requireNonNull(hook);}
    public Path file(UUID source){return directory.resolve(Objects.requireNonNull(source)+".notes.json");}
    public Path importedFile(UUID source){return directory.resolve(Objects.requireNonNull(source)+".imported-notes.json");}
    public UUID sessionId(){return sessionId;}public String lastError(){return lastError;}public synchronized boolean writerStarted(){return worker!=null;}
    public CompletableFuture<ReviewAnnotations> load(UUID source){Objects.requireNonNull(source);return submit(()->read(source));}
    public CompletableFuture<ReviewAnnotations> loadImported(UUID source){Objects.requireNonNull(source);return submit(()->read(source,importedFile(source)));}
    public CompletableFuture<ReviewAnnotations> save(long expectedRevision,ReviewAnnotations next){Objects.requireNonNull(next);if(expectedRevision<0||next.revision()!=expectedRevision+1)throw new IllegalArgumentException("Неверная ревизия заметок");return submit(()->{var target=file(next.sourceMatchId());FileIdentity previousIdentity=optionalIdentity(target);var previous=read(next.sourceMatchId());if(previous.revision()!=expectedRevision||!next.edits().subList(0,previous.edits().size()).equals(previous.edits()))throw new IOException("Заметки изменились в другом окне. Перезагрузи их перед правкой.");String encoded=ReviewAnnotationCodec.encode(next);safeParents();Files.createDirectories(directory);safeParents();if(!Objects.equals(previousIdentity,optionalIdentity(target)))throw new IOException("Файл заметок изменился перед записью");write(target,encoded,previousIdentity);if(!read(next.sourceMatchId()).equals(next))throw new IOException("Не удалось подтвердить сохранённую ревизию");return next;},file(next.sourceMatchId()));}
    private ReviewAnnotations read(UUID source)throws IOException{return read(source,file(source));}
    private ReviewAnnotations read(UUID source,Path path)throws IOException{safeParents();var before=optionalIdentity(path);if(before==null)return ReviewAnnotations.empty(source);if(before.size()>ReviewAnnotationCodec.MAX_BYTES)throw new IOException("Файл заметок превышает допустимый размер");byte[] bytes;try(var input=Files.newInputStream(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){bytes=input.readNBytes(ReviewAnnotationCodec.MAX_BYTES+1);}safeParents();if(!before.equals(optionalIdentity(path))||bytes.length!=before.size())throw new IOException("Файл заметок изменился во время чтения");if(bytes.length>ReviewAnnotationCodec.MAX_BYTES)throw new IOException("Файл заметок превышает допустимый размер");String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();try{var value=ReviewAnnotationCodec.decode(text);if(!value.sourceMatchId().equals(source))throw new IllegalArgumentException("Заметки другого матча");return value;}catch(RuntimeException failure){throw new IOException("Файл заметок не прочитан; оригинал сохранён",failure);}}
    private static Identity identity(Path path,boolean file)throws IOException{var a=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);Path real=path.toRealPath(),noLinks=path.toRealPath(LinkOption.NOFOLLOW_LINKS);if(a.isSymbolicLink()||a.isOther()||file&&!a.isRegularFile()||!file&&!a.isDirectory()||!real.equals(noLinks))throw new IOException("Неподдерживаемый тип файла заметок");return new Identity(a.fileKey(),noLinks,a.creationTime());}
    private static FileIdentity optionalIdentity(Path path)throws IOException{if(!Files.exists(path,LinkOption.NOFOLLOW_LINKS))return null;var base=identity(path,true);var a=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);return new FileIdentity(base,a.size(),a.lastModifiedTime());}
    private void safeParents()throws IOException{Path at=directory.getRoot();for(Path component:directory){at=at.resolve(component);if(!Files.exists(at,LinkOption.NOFOLLOW_LINKS))break;identity(at,false);}}
    private void write(Path target,String encoded,FileIdentity expected)throws IOException{
        var parent=identity(directory,false);Path temporary=directory.resolve(".notes-"+target.getFileName()+".pending");
        try{Files.createFile(temporary);}catch(FileAlreadyExistsException failure){throw new IOException("Остался незавершённый файл заметок; исходные заметки сохранены",failure);}
        var owned=identity(temporary,true);byte[] bytes=encoded.getBytes(StandardCharsets.UTF_8);
        try{
            try(var output=Files.newOutputStream(temporary,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING,LinkOption.NOFOLLOW_LINKS)){output.write(bytes);}
            hook.beforeCommit(target);safeParents();
            if(!parent.equals(identity(directory,false))||!owned.equals(identity(temporary,true))||!Objects.equals(expected,optionalIdentity(target)))throw new IOException("Файлы заметок изменились перед подтверждением записи");
            byte[] staged;try(var input=Files.newInputStream(temporary,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){staged=input.readNBytes(ReviewAnnotationCodec.MAX_BYTES+1);}
            if(!Arrays.equals(bytes,staged))throw new IOException("Содержимое временного файла заметок изменилось");
            safeParents();if(!parent.equals(identity(directory,false))||!owned.equals(identity(temporary,true))||!Objects.equals(expected,optionalIdentity(target)))throw new IOException("Файлы заметок изменились перед переименованием");
            try{Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}catch(AtomicMoveNotSupportedException failure){Files.move(temporary,target,StandardCopyOption.REPLACE_EXISTING);}
            safeParents();identity(target,true);
        }catch(IOException|RuntimeException failure){
            // Windows may tunnel creation times and expose no fileKey. A failed operation
            // never deletes a pathname on that weak identity. One fixed pending slot per
            // source also prevents repeated failures from allocating unbounded temp files.
            throw failure;
        }
    }
    @FunctionalInterface private interface Job<T>{T run()throws Exception;}
    private <T> CompletableFuture<T> submit(Job<T> job){return submit(job,null);}
    private synchronized <T> CompletableFuture<T> submit(Job<T> job,Path write){
        var result=new CompletableFuture<T>();if(closed){result.completeExceptionally(new IllegalStateException("Хранилище заметок закрыто"));return result;}
        if(worker==null)worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(1),task->{var thread=new Thread(task,"ExpertPvP review notes");thread.setDaemon(true);return thread;},new ThreadPoolExecutor.AbortPolicy());
        if(write!=null)PENDING_WRITES.merge(write,1,Integer::sum);
        try{worker.execute(()->{
            try{result.complete(job.run());}
            catch(Exception failure){lastError=failure.getMessage()==null?"Не удалось обработать заметки":failure.getMessage();try{errors.accept(lastError);}catch(RuntimeException ignored){}result.completeExceptionally(failure);}
            finally{if(write!=null)PENDING_WRITES.computeIfPresent(write,(path,count)->count==1?null:count-1);}
        });}catch(RejectedExecutionException failure){if(write!=null)PENDING_WRITES.computeIfPresent(write,(path,count)->count==1?null:count-1);result.completeExceptionally(new IllegalStateException("Предыдущая операция с заметками ещё выполняется",failure));}
        return result;
    }
    @Override public synchronized void close(){if(closed)return;closed=true;if(worker!=null)worker.shutdown();}
}
