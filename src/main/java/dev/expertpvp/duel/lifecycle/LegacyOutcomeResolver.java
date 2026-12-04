package dev.expertpvp.duel.lifecycle;

import dev.expertpvp.duel.DuelText;
import java.util.*;
import java.util.regex.Pattern;
import static dev.expertpvp.duel.lifecycle.LifecycleEvent.Outcome;

/** Only server result sentences, never a substring of player chat or a guessed score. */
public final class LegacyOutcomeResolver {
    private static final Pattern WIN=Pattern.compile("^([a-z0-9_]{1,16}|[a-z]+(?: [a-z]+)* team) has won the (game|round)[!.]$",Pattern.CASE_INSENSITIVE);
    private static final Pattern DRAW=Pattern.compile("^(?:the )?(game|round) was a draw[!.]$",Pattern.CASE_INSENSITIVE);
    private static final Set<String> COLORS=Set.of("red","blue","green","yellow","aqua","gold","white","black","gray","grey","dark red","dark blue","dark green","dark aqua","dark gray","light purple","dark purple");
    private LegacyOutcomeResolver(){}
    public static String normalized(String text){return DuelText.clean(text).toLowerCase(Locale.ROOT);}
    public static boolean lobby(String text){return normalized(text).equals("welcome back to the lobby.");}
    public static Set<String> teams(Collection<String> aliases){
        Set<String> names=new HashSet<>();for(String alias:aliases){if(alias==null)continue;String name=normalized(alias).replace('_',' ');if(COLORS.contains(name))name+=" team";if(name.endsWith(" team")&&COLORS.contains(name.substring(0,name.length()-5)))names.add(name);}
        return Set.copyOf(names);
    }
    public static Outcome resolve(String message,String ownName,Set<String> ownTeams,boolean round){
        String text=normalized(message),kind=round?"round":"game";
        if(round)text=text.replaceFirst("[.!] they need to win [0-9]{1,3} more rounds? to win[.!]$",".");
        var draw=DRAW.matcher(text);
        if(draw.matches()&&draw.group(1).equalsIgnoreCase(kind))return Outcome.DRAW;
        var winner=WIN.matcher(text);if(!winner.matches()||!winner.group(2).equalsIgnoreCase(kind))return Outcome.UNKNOWN;
        String name=winner.group(1).toLowerCase(Locale.ROOT);
        if(name.endsWith(" team"))return ownTeams.isEmpty()?Outcome.UNKNOWN:ownTeams.contains(name)?Outcome.WIN:Outcome.LOSS;
        String self=normalized(ownName);if(!self.matches("[a-z0-9_]{1,16}"))return Outcome.UNKNOWN;
        return name.equals(self)?Outcome.WIN:Outcome.LOSS;
    }
}
