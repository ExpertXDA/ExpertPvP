package dev.expertpvp.replay.storage;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;

/** Trusted caller chooses one managed directory; journal metadata never chooses filesystem paths. */
final class EprjPaths {
    private EprjPaths(){}
    static Path directory(Path input)throws IOException{
        Path path=input.toAbsolutePath().normalize();
        if(!Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS))throw new EprjException("PATH","Managed parent must already be a directory");
        for(Path part=path;part!=null;part=part.getParent()){
            BasicFileAttributes attrs=Files.readAttributes(part,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(attrs.isSymbolicLink()||attrs.isOther())throw new EprjException("PATH","Symbolic/reparse parent is not allowed");
        }
        if(!path.toRealPath().equals(path.toRealPath(LinkOption.NOFOLLOW_LINKS)))throw new EprjException("PATH","Junction/reparse parent is not allowed");
        return path.toRealPath();
    }
    static Path newFile(Path input,String suffix)throws IOException{
        Path absolute=input.toAbsolutePath().normalize();String name=absolute.getFileName().toString();
        if(!name.matches("[A-Za-z0-9_-]{1,64}"+java.util.regex.Pattern.quote(suffix)))throw new EprjException("PATH","Unsafe managed filename");
        Path directory=directory(absolute.getParent());Path path=directory.resolve(name);
        if(Files.exists(path,LinkOption.NOFOLLOW_LINKS))throw new FileAlreadyExistsException(path.toString());return path;
    }
    static void absent(Path path)throws IOException{if(Files.exists(path,LinkOption.NOFOLLOW_LINKS))throw new FileAlreadyExistsException(path.toString());}
}
