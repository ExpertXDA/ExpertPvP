package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.playback.SceneSnapshot;
import java.util.Objects;

/**
 * Geometric configured ROI is known only when valid capture_bounds metadata exists at this cursor.
 * An absent section inside those bounds is UNKNOWN; only outside bounds is OUTSIDE_CAPTURE.
 */
public final class SceneCoverage {
    private SceneCoverage(){}
    public record Cell(Coverage coverage,int stateId){public boolean knownAir(){return coverage==Coverage.KNOWN&&stateId==1;}}
    public static Coverage section(SceneSnapshot scene,SectionPos position){
        Objects.requireNonNull(scene);if(outside(scene,position))return Coverage.OUTSIDE_CAPTURE;
        var found=scene.sections().get(position);return found==null?Coverage.UNKNOWN:found.assignment().coverage();
    }
    public static Cell cell(SceneSnapshot scene,SectionPos position,int index){
        if(index<0||index>=4096)throw new IllegalArgumentException("Cell index outside section");
        Objects.requireNonNull(scene);if(outside(scene,position))return new Cell(Coverage.OUTSIDE_CAPTURE,0);
        var found=scene.sections().get(position);if(found==null)return new Cell(Coverage.UNKNOWN,0);
        Coverage declared=found.assignment().coverage();int state=found.cells().stateAt(index);
        if(declared==Coverage.OUTSIDE_CAPTURE)return new Cell(Coverage.OUTSIDE_CAPTURE,0);
        if(state==0)return new Cell(Coverage.UNKNOWN,0);
        return new Cell(declared==Coverage.UNRESOLVED_RESOURCE?Coverage.UNRESOLVED_RESOURCE:Coverage.KNOWN,state);
    }
    private static boolean outside(SceneSnapshot scene,SectionPos position){return CaptureBoundsV1.find(scene).map(bounds->!bounds.contains(position)).orElse(false);}
}
