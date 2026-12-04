package dev.expertpvp.review;

import dev.expertpvp.analytics.AnalyticsModel.*;
import dev.expertpvp.timeline.TimelineStamp;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Append-only sidecar edits. Source moments, statistics and EPRJ bytes are never rewritten. */
public record ReviewAnnotations(UUID sourceMatchId,long revision,List<Edit> edits){
    public static final int MAX_EDITS=1024,MAX_TEXT_BYTES=1024;
    public record Note(long targetTimeUs,Long sourceEventSeq,Long roundId,TimelineStamp sourceStamp,String text){
        public Note{if(targetTimeUs<0||sourceEventSeq!=null&&sourceEventSeq<1||roundId!=null&&roundId<1)throw new IllegalArgumentException("Неверная привязка заметки");Objects.requireNonNull(text);text=text.strip();if(text.isEmpty()||text.getBytes(StandardCharsets.UTF_8).length>MAX_TEXT_BYTES||text.codePoints().anyMatch(cp->cp==0||Character.getType(cp)==Character.SURROGATE))throw new IllegalArgumentException("Заметка пустая или слишком длинная");if(sourceStamp!=null&&(sourceEventSeq==null||sourceStamp.timeUs()!=targetTimeUs||sourceStamp.eventSeq()!=sourceEventSeq))throw new IllegalArgumentException("Исходная отметка не совпадает с привязкой");}
    }
    public record Edit(TimelineStamp stamp,UUID editSessionId,UUID noteId,boolean removed,Note note){
        public Edit{Objects.requireNonNull(stamp);Objects.requireNonNull(editSessionId);Objects.requireNonNull(noteId);if(removed&&note!=null||!removed&&note==null)throw new IllegalArgumentException("Неверная операция над заметкой");}
    }
    public ReviewAnnotations{
        Objects.requireNonNull(sourceMatchId);edits=List.copyOf(edits);if(revision!=edits.size()||edits.size()>MAX_EDITS)throw new IllegalArgumentException("Лимит истории заметок");
        TimelineStamp previous=null;var ticks=new HashMap<UUID,Long>();var active=new HashSet<UUID>();var seen=new HashSet<UUID>();
        for(var edit:edits){if(previous!=null&&(edit.stamp().timeUs()<=previous.timeUs()||edit.stamp().eventSeq()<=previous.eventSeq()))throw new IllegalArgumentException("Нарушен порядок правок");var tick=ticks.put(edit.editSessionId(),edit.stamp().clientTickSeq());if(tick!=null&&tick>edit.stamp().clientTickSeq())throw new IllegalArgumentException("Тик правки движется назад в одной сессии");if(edit.removed()){if(!active.remove(edit.noteId()))throw new IllegalArgumentException("Удалять можно только существующую ручную заметку");}else{if(!edit.noteId().equals(noteId(sourceMatchId,edit.stamp().eventSeq()))||!seen.add(edit.noteId()))throw new IllegalArgumentException("Повторная или неверная идентичность заметки");active.add(edit.noteId());}previous=edit.stamp();}
    }
    public static ReviewAnnotations empty(UUID source){return new ReviewAnnotations(source,0,List.of());}
    public static UUID noteId(UUID source,long eventSeq){return UUID.nameUUIDFromBytes((source+":manual:"+eventSeq).getBytes(StandardCharsets.UTF_8));}
    public ReviewAnnotations append(Edit edit){var list=new ArrayList<>(edits);list.add(edit);return new ReviewAnnotations(sourceMatchId,revision+1,list);}
    public Map<UUID,KeyMoment> activeMoments(){var result=new LinkedHashMap<UUID,KeyMoment>();for(var edit:edits){if(edit.removed())result.remove(edit.noteId());else{var note=edit.note();var target=note.sourceStamp()!=null?note.sourceStamp():new TimelineStamp(note.targetTimeUs(),note.sourceEventSeq()==null?edit.stamp().eventSeq():note.sourceEventSeq(),edit.stamp().clientTickSeq());result.put(edit.noteId(),new KeyMoment(edit.noteId(),target,note.roundId(),MomentKind.MANUAL,Quality.OBSERVED,Set.of(Provenance.MANUAL),null,note.sourceEventSeq(),Map.of(),note.text()));}}return Collections.unmodifiableMap(result);}
}
