package dev.expertpvp.appearance;

import java.util.Objects;

public record AppearanceTarget(Scope scope,String key,String serverId) {
    public enum Scope { GLOBAL, WINDOW, WIDGET }
    public AppearanceTarget {Objects.requireNonNull(scope);if(scope==Scope.GLOBAL)key="global";else key=AppearanceState.key(key);if(serverId!=null)serverId=AppearanceState.key(serverId);}
    public static AppearanceTarget global(){return new AppearanceTarget(Scope.GLOBAL,"global",null);}
    public String windowId(){if(scope==Scope.WINDOW)return key;if(scope==Scope.WIDGET){int dot=key.indexOf('.');return dot>0?key.substring(0,dot):"hud";}return null;}
    public String widgetId(){return scope==Scope.WIDGET?key:null;}
}
