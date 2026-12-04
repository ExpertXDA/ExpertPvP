package dev.expertpvp.test.p6.candidate;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import java.util.List;
import java.util.Set;

/** FPS comparisons do not even install timing wrappers; the common wall-frame probe remains identical. */
public final class ReplayP6TimingPlugin implements IMixinConfigPlugin {
    public void onLoad(String pkg){}public String getRefMapperConfig(){return null;}
    public boolean shouldApplyMixin(String target,String mixin){return true;}
    public void acceptTargets(Set<String> mine,Set<String> other){}
    public List<String> getMixins(){return Boolean.getBoolean("expertpvp.p6.profile")?List.of("ReplayP6ModuleTimingMixin","ReplayP6ObserverTimingMixin","ReplayP6CaptureTimingMixin","ReplayP6CaptureRouterTimingMixin","ReplayP6CombatRouterTimingMixin","ReplayP6TranslatorTimingMixin","ReplayP6RecorderTimingMixin","ReplayP6CalibrationTimingMixin"):List.of();}
    public void preApply(String name,ClassNode node,String mixin,IMixinInfo info){}
    public void postApply(String name,ClassNode node,String mixin,IMixinInfo info){}
}
