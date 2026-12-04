package dev.expertpvp.replay.capture.platform;

import dev.expertpvp.replay.model.EprjModel;

/** Explicit semantic names, never foreign enum ordinals or classes supplied by a recording. */
public final class CaptureMappings {
    public record Mapped<T>(T value,long fidelityMask){}
    private CaptureMappings(){}
    public static Mapped<EprjModel.Pose> pose(String officialName){
        try{return new Mapped<>(EprjModel.Pose.valueOf(officialName),0);}
        catch(IllegalArgumentException|NullPointerException ex){return new Mapped<>(EprjModel.Pose.STANDING,EprjModel.Fidelity.UNSUPPORTED_POSE.bit());}
    }
    public static Mapped<EprjModel.UseAnimation> useAnimation(String officialName){
        try{return new Mapped<>(EprjModel.UseAnimation.valueOf(officialName),0);}
        catch(IllegalArgumentException|NullPointerException ex){return new Mapped<>(EprjModel.UseAnimation.NONE,EprjModel.Fidelity.UNSUPPORTED_ANIMATION.bit());}
    }
    public static EprjModel.ProjectileKind projectile(String key){
        return switch(key){
            case "minecraft:arrow"->EprjModel.ProjectileKind.ARROW;
            case "minecraft:spectral_arrow"->EprjModel.ProjectileKind.SPECTRAL_ARROW;
            case "minecraft:trident"->EprjModel.ProjectileKind.TRIDENT;
            case "minecraft:ender_pearl"->EprjModel.ProjectileKind.ENDER_PEARL;
            case "minecraft:snowball"->EprjModel.ProjectileKind.SNOWBALL;
            case "minecraft:egg"->EprjModel.ProjectileKind.EGG;
            case "minecraft:fireball"->EprjModel.ProjectileKind.FIREBALL;
            case "minecraft:small_fireball"->EprjModel.ProjectileKind.SMALL_FIREBALL;
            case "minecraft:dragon_fireball"->EprjModel.ProjectileKind.DRAGON_FIREBALL;
            case "minecraft:wind_charge"->EprjModel.ProjectileKind.WIND_CHARGE;
            case "minecraft:breeze_wind_charge"->EprjModel.ProjectileKind.BREEZE_WIND_CHARGE;
            default->null;
        };
    }
}
