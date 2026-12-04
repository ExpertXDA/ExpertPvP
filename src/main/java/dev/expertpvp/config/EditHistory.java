package dev.expertpvp.config;

import java.util.ArrayDeque;
import java.util.Deque;

public final class EditHistory {
    private static final int LIMIT = 100;
    private final Deque<String> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    public void record(ClientConfig before) { recordJson(ConfigManager.JSON.toJson(before)); }
    public void recordJson(String before) {
        if (!undo.isEmpty() && undo.peek().equals(before)) return;
        undo.push(before); while (undo.size()>LIMIT) undo.removeLast(); redo.clear();
    }
    public ClientConfig undo(ClientConfig current) { return move(undo,redo,current); }
    public ClientConfig redo(ClientConfig current) { return move(redo,undo,current); }
    private ClientConfig move(Deque<String> from,Deque<String> to,ClientConfig current) {
        if(from.isEmpty())return current;
        to.push(ConfigManager.JSON.toJson(current));
        return ConfigManager.JSON.fromJson(from.pop(),ClientConfig.class);
    }
}
