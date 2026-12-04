package dev.expertpvp.replay.storage.fs;

import java.util.Objects;

/** JSON-safe identity of the actual opened file; no native handle or imported path instruction. */
public record FileIdentity(String volumeSerial,String fileId,String finalPath,long size,String sha256,int links) {
    public FileIdentity {
        Objects.requireNonNull(volumeSerial);Objects.requireNonNull(fileId);Objects.requireNonNull(finalPath);Objects.requireNonNull(sha256);
        if(!volumeSerial.matches("[0-9a-f]{16}")||!fileId.matches("[0-9a-f]{32}")||!sha256.matches("[0-9a-f]{64}")||size<0||links!=1||finalPath.isEmpty())throw new IllegalArgumentException("Invalid guarded file identity");
    }
    public boolean sameObject(FileIdentity other){return other!=null&&volumeSerial.equals(other.volumeSerial)&&fileId.equals(other.fileId);}
    public boolean matches(FileIdentity other){return sameObject(other)&&finalPath.equalsIgnoreCase(other.finalPath)&&size==other.size&&sha256.equals(other.sha256)&&links==other.links;}
}
