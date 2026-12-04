package dev.expertpvp.test.p6.candidate.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.expertpvp.modules.ReplayRecordingController;
import dev.expertpvp.replay.capture.CaptureSettings;
import dev.expertpvp.replay.model.EprjModel.TimedEvent;
import dev.expertpvp.timeline.EventTimeline;
import dev.expertpvp.test.p6.shared.ReplayP6Samples;
import org.spongepowered.asm.mixin.Mixin;
import java.util.List;
import java.util.Set;
import java.util.UUID;
@Mixin(value=ReplayRecordingController.class,remap=false)
public abstract class ReplayP6RecorderTimingMixin {
    @WrapMethod(method="start") private boolean p6$start(ReplayRecordingController.Context context,EventTimeline timeline,CaptureSettings settings,long seq,List<TimedEvent> prelude,Set<UUID> participants,Operation<Boolean> original){int mask=ReplayP6Samples.enter(ReplayP6Samples.MODULE|ReplayP6Samples.RECORDER);try{boolean started=original.call(context,timeline,settings,seq,prelude,participants);if(started)ReplayP6Samples.mark("recording-active",seq);return started;}finally{ReplayP6Samples.exit(mask);}}
}
