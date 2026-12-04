package dev.expertpvp.duel;

/** Visible server output only. No entity, movement or hidden scoreboard data. */
public record DuelEvent(long id,long millis,Source source,Change change,String text) {
    public enum Source { SYSTEM, TITLE, SUBTITLE, ACTIONBAR, SCOREBOARD, MARKER }
    public enum Change { APPEARED, DISAPPEARED }
    public enum Role { NONE, QUEUE, COUNTDOWN, MATCH_START, ROUND_START, ROUND_END, MATCH_END, CANCEL, MATCH_ACCEPTED }
}
