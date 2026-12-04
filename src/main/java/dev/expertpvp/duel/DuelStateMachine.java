package dev.expertpvp.duel;

/** Explicit lifecycle. Queue and active match never expire merely because time passed. */
public final class DuelStateMachine {
    public enum State { IDLE, QUEUED, COUNTDOWN, PREPARING, ACTIVE, ENDED }
    public enum Signal { QUEUE, COUNTDOWN, ACCEPT, START, ROUND_START, ROUND_END, END, CANCEL }
    private State state=State.IDLE;
    private boolean roundActive;
    public State state(){return state;}
    public boolean accept(Signal signal,long now){
        switch(signal){
            case QUEUE -> {if(state==State.IDLE||state==State.ENDED){state=State.QUEUED;roundActive=false;}}
            case COUNTDOWN -> {if(state!=State.ACTIVE&&state!=State.PREPARING)state=State.COUNTDOWN;}
            case ACCEPT -> {if(state!=State.ACTIVE&&state!=State.PREPARING){state=State.PREPARING;roundActive=false;return true;}}
            case START -> {if(state!=State.ACTIVE){state=State.ACTIVE;roundActive=true;return true;}}
            case ROUND_START -> {if(state==State.ACTIVE&&!roundActive){roundActive=true;return true;}}
            case ROUND_END -> roundActive=false;
            case END -> {if(state!=State.IDLE)state=State.ENDED;roundActive=false;}
            case CANCEL -> reset();
        }
        return false;
    }
    public void reset(){state=State.IDLE;roundActive=false;}
}
