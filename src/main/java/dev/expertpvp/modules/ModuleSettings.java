package dev.expertpvp.modules;

import java.util.*;

/** Global collection consent lives outside HUD presets. No constructor starts collection or IO. */
public final class ModuleSettings {
    public static final int SCHEMA=1;
    public int schemaVersion=SCHEMA;
    public boolean analyticsEnabled;
    public boolean recordingEnabled;
    public boolean autoOpenReview=true;
    public boolean trackKeyMoments=true;
    public boolean manualControls=true;
    public String onboardingCompletedVersion;
    public String whatsNewSeenVersion;
    public Retention retention=Retention.DELETE_AFTER_REVIEW;
    public int keepTempDays=7,keepTempCount=20;
    public long keepTempBytes=2L*1024*1024*1024;
    public long matchQuotaBytes=512L*1024*1024;
    public int cellsPerTick=4096,entityTracks=64;
    public boolean askBeforeSave=true,askBeforeExport=true,offerAnonymization=true;
    public Map<String,ServerOverride> servers=new LinkedHashMap<>();
    public enum Retention {DELETE_AFTER_REVIEW,KEEP_TEMP}
    public static final class ServerOverride {
        public Boolean analyticsEnabled,recordingEnabled,autoOpenReview;
    }
    public record Effective(boolean analyticsEnabled,boolean recordingEnabled,boolean autoOpenReview){ }
    public Effective effective(String profileId){
        ServerOverride override=servers.get(profileId);
        return new Effective(override==null||override.analyticsEnabled==null?analyticsEnabled:override.analyticsEnabled,
            override==null||override.recordingEnabled==null?recordingEnabled:override.recordingEnabled,
            override==null||override.autoOpenReview==null?autoOpenReview:override.autoOpenReview);
    }
    public void validate(){
        if(schemaVersion!=SCHEMA)throw new IllegalArgumentException("Unsupported module settings schema "+schemaVersion);
        if(retention==null)throw new IllegalArgumentException("Missing retention policy");
        if(keepTempDays<1||keepTempDays>3650||keepTempCount<1||keepTempCount>10000||keepTempBytes<1024*1024||keepTempBytes>2_147_483_648L*100)
            throw new IllegalArgumentException("Invalid temporary retention policy");
        if(matchQuotaBytes<1024*1024||matchQuotaBytes>2_147_483_648L||cellsPerTick<1||cellsPerTick>8192||entityTracks<16||entityTracks>256)
            throw new IllegalArgumentException("Capture setting exceeds hard bounds");
        if(servers==null||servers.size()>128)throw new IllegalArgumentException("Server override cap 128");
        for(var entry:servers.entrySet())if(entry.getKey()==null||entry.getKey().isBlank()||entry.getKey().length()>128||entry.getKey().chars().anyMatch(Character::isISOControl)||entry.getValue()==null)
            throw new IllegalArgumentException("Invalid server profile override");
        for(String version:new String[]{onboardingCompletedVersion,whatsNewSeenVersion})if(version!=null&&(version.length()>64||version.chars().anyMatch(Character::isISOControl)))
            throw new IllegalArgumentException("Invalid onboarding version");
    }
}
