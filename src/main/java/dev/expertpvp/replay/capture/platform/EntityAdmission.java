package dev.expertpvp.replay.capture.platform;

import java.util.*;

/** Bounded priority policy shared with unit fixtures; no game object is read by this class. */
public final class EntityAdmission<K> {
    public record Candidate(boolean participant,int priority,double distanceSquared){
        public Candidate{if(priority<0||!Double.isFinite(distanceSquared)||distanceSquared<0)throw new IllegalArgumentException("Invalid candidate");}
    }
    public record Decision<K>(boolean accepted,K evicted){}
    private final int capacity,reserve;
    private final LinkedHashMap<K,Candidate> admitted=new LinkedHashMap<>();
    public EntityAdmission(int capacity,int reserve){
        if(capacity<1||capacity>256||reserve<0||reserve>capacity)throw new IllegalArgumentException("Invalid entity admission policy");
        this.capacity=capacity;this.reserve=reserve;
    }
    public int size(){return admitted.size();}
    public void remove(K key){admitted.remove(key);}
    public void clear(){admitted.clear();}
    public Decision<K> offer(K key,Candidate candidate){
        if(admitted.containsKey(key)){admitted.put(key,candidate);return new Decision<>(true,null);}
        int nonparticipants=0;for(Candidate value:admitted.values())if(!value.participant())nonparticipants++;
        boolean needsVictim=admitted.size()>=capacity||!candidate.participant()&&nonparticipants>=capacity-reserve;
        K victim=null;Candidate worst=null;
        if(needsVictim){
            for(var entry:admitted.entrySet()){
                Candidate value=entry.getValue();if(value.participant())continue;
                if(worst==null||compare(value,worst)>0){victim=entry.getKey();worst=value;}
            }
            if(victim==null||!candidate.participant()&&compare(candidate,worst)>=0)return new Decision<>(false,null);
            admitted.remove(victim);
        }
        admitted.put(key,candidate);return new Decision<>(true,victim);
    }
    private static int compare(Candidate a,Candidate b){int priority=Integer.compare(a.priority(),b.priority());return priority!=0?priority:Double.compare(a.distanceSquared(),b.distanceSquared());}
}
