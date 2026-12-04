package dev.expertpvp.replay.storage.fs;

import java.io.IOException;

/** A failure receipt; native close uncertainty is never translated into a successful release. */
public final class ManagedFsException extends IOException {
    private final ManagedFileAccess.Code code;
    private final int win32Error;
    public ManagedFsException(ManagedFileAccess.Code code,String message){this(code,0,message,null);}
    public ManagedFsException(ManagedFileAccess.Code code,int win32Error,String message,Throwable cause){super(message,cause);this.code=code;this.win32Error=win32Error;}
    public ManagedFileAccess.Code code(){return code;}
    public int win32Error(){return win32Error;}
}
