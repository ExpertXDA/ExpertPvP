package dev.expertpvp.duel;

import java.util.*;
import static dev.expertpvp.duel.DuelEvent.*;

public final class DuelRecording {
    public static final int LIMIT=1600;
    public int schemaVersion=1;
    public String id=UUID.randomUUID().toString(),server="",self="",created="",stopReason="manual";
    public List<Row> rows=new ArrayList<>();
    public static final class Row {
        public long id,millis,lastMillis;
        public int count=1;
        public Source source;
        public Change change=Change.APPEARED;
        public String text="",pattern="";
        public Role role=Role.NONE,suggestion=Role.NONE;
        public ServerDuelProfile.Match match=ServerDuelProfile.Match.TEMPLATE;
        public DuelEvent event(){return new DuelEvent(id,millis,source,change,text);}
        public ServerDuelProfile.Rule rule(){
            var rule=new ServerDuelProfile.Rule(source,role,pattern,match);rule.change=change;return rule;
        }
    }
    public void validate(){
        if(schemaVersion!=1||id==null||!id.matches("[A-Za-z0-9_-]{1,64}")||server==null||server.isBlank()||server.length()>255||self==null||self.length()>32
                ||created==null||rows==null||rows.size()>LIMIT)throw new IllegalArgumentException("record_invalid");
        for(Row row:rows)if(row==null||row.text==null||row.text.length()>256||row.pattern==null||row.pattern.length()>256
                ||row.source==null||row.change==null||row.role==null||row.match==null||row.suggestion==null||row.millis<0||row.count<1)
            throw new IllegalArgumentException("record_invalid");
    }
    public List<ServerDuelProfile.Rule> selectedRules(){
        var result=new ArrayList<ServerDuelProfile.Rule>();var seen=new HashSet<String>();
        for(var row:rows)if(row.role!=Role.NONE&&row.source!=Source.MARKER){
            var rule=row.rule();rule.compile();
            String key=rule.source+":"+rule.change+":"+rule.role+":"+rule.match+":"+rule.pattern;
            if(seen.add(key))result.add(rule);
        }
        return result;
    }
}
