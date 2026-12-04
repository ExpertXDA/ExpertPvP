package dev.expertpvp.replay.storage.library;

import dev.expertpvp.modules.ModuleSettings;
import java.time.*;
import java.util.*;
import static dev.expertpvp.replay.storage.library.StorageModel.*;

/** Pure policy predicates; filesystem observations and final lease/protection checks belong to storage. */
public final class ReplayRetention {
    public record Policy(ModuleSettings.Retention mode,int days,int count,long bytes) {
        public Policy {
            Objects.requireNonNull(mode);
            if(days<1||days>3650||count<1||count>10000||bytes<1024*1024||bytes>2147483648L*100)
                throw new IllegalArgumentException("Retention policy bounds");
        }
        public static Policy from(ModuleSettings settings) { settings.validate();return new Policy(settings.retention,settings.keepTempDays,settings.keepTempCount,settings.keepTempBytes); }
    }
    public record Pressure(long temporaryLogicalMatches,long temporaryPhysicalBytes) {
        public Pressure { if(temporaryLogicalMatches<0||temporaryPhysicalBytes<0)throw new IllegalArgumentException("Negative pressure"); }
    }
    private ReplayRetention() { }
    /** Future wall times never become old when a wall clock moves backwards. Equality is expired. */
    public static boolean expired(long createdMillis,long nowMillis,int days) {
        if(createdMillis<0||days<1)throw new IllegalArgumentException("Invalid age input");
        if(nowMillis<createdMillis)return false;
        long age;
        try { age=Math.subtractExact(nowMillis,createdMillis); }
        catch(ArithmeticException overflow) { return true; }
        return age>=Math.multiplyExact((long)days,86_400_000L);
    }
    public static boolean pressure(Policy policy,Pressure actual) {
        return policy.mode()==ModuleSettings.Retention.KEEP_TEMP
            &&(actual.temporaryLogicalMatches()>policy.count()||actual.temporaryPhysicalBytes()>policy.bytes());
    }
    public static boolean eligible(View view,Policy policy,Pressure actual,long nowMillis,boolean hasActiveReview) {
        if(view.automaticallyProtected()||hasActiveReview)return false;
        if(view.deleteRequested())return true;
        return policy.mode()==ModuleSettings.Retention.DELETE_AFTER_REVIEW
            ?view.reviewed():expired(view.createdMillis(),nowMillis,policy.days())||pressure(policy,actual);
    }
    /** UUID tie break keeps cleanup deterministic without treating import/source IDs as timestamps. */
    public static final Comparator<View> OLDEST=Comparator.comparingLong(View::createdMillis).thenComparing(v->v.id().toString());
}
