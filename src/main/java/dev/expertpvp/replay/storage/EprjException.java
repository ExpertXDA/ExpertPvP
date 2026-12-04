package dev.expertpvp.replay.storage;

import java.io.IOException;

/** Checked rejection of malformed, unsupported or over-budget journal input. */
public final class EprjException extends IOException {
    private final String code;
    public EprjException(String code,String detail){super(code+": "+detail);this.code=code;}
    public EprjException(String code,String detail,Throwable cause){super(code+": "+detail,cause);this.code=code;}
    public String code(){return code;}
}
