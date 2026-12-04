package dev.expertpvp.replay.storage;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;

/** Worker-only file ownership seam. The managed client supplies its verified handle implementation. */
public interface EprjJournalIo {
    interface Channel extends SeekableByteChannel { void force(boolean metadata)throws IOException; }
    Channel openNew(Path path,boolean readable)throws IOException;
    /** Move only a previously closed owned channel; managed implementations compare its actual identity. */
    void moveClosed(Path source,Path destination)throws IOException;
    /** Pure-core/internal compatibility strategy; production managed recording supplies the strong FS adapter. */
    EprjJournalIo NIO=new EprjJournalIo(){
        public Channel openNew(Path path,boolean readable)throws IOException {
            Set<OpenOption> options=new HashSet<>(List.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS));
            if(readable)options.add(StandardOpenOption.READ);
            if(System.getProperty("os.name","").startsWith("Windows"))options.add(com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE);
            FileChannel channel=FileChannel.open(path,options);
            return new Channel(){
                public int read(ByteBuffer buffer)throws IOException{return channel.read(buffer);}
                public int write(ByteBuffer buffer)throws IOException{return channel.write(buffer);}
                public long position()throws IOException{return channel.position();}
                public SeekableByteChannel position(long value)throws IOException{channel.position(value);return this;}
                public long size()throws IOException{return channel.size();}
                public SeekableByteChannel truncate(long value)throws IOException{channel.truncate(value);return this;}
                public void force(boolean metadata)throws IOException{channel.force(metadata);}
                public boolean isOpen(){return channel.isOpen();}
                public void close()throws IOException{channel.close();}
            };
        }
        public void moveClosed(Path source,Path destination)throws IOException{EprjPaths.absent(destination);Files.move(source,destination);}
    };
}
