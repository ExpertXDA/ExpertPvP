package dev.expertpvp.replay.capture.platform;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BoundedDiscoveryTest {
    @Test void anExistingObjectEnteringTheRoiIsFoundWithoutABirthEvent(){
        class Existing {int x=100;}
        Existing existing=new Existing();List<Existing> world=List.of(existing);var discovery=new BoundedDiscovery<Existing>();List<Existing> captured=new ArrayList<>();
        discovery.scan(world,128,()->true,entity->{if(Math.abs(entity.x)<10)captured.add(entity);});assertTrue(captured.isEmpty());
        existing.x=0;
        discovery.scan(world,128,()->true,entity->{if(Math.abs(entity.x)<10)captured.add(entity);});
        assertEquals(List.of(existing),captured);assertTrue(discovery.restarts()>=1);
    }
    @Test void oneTickNeverWrapsRepeatedlyAndEveryVisitHonoursTheCountCap(){
        var discovery=new BoundedDiscovery<Integer>();List<Integer> seen=new ArrayList<>();List<Integer> world=List.of(1,2,3,4,5);
        assertEquals(2,discovery.scan(world,2,()->true,seen::add));assertEquals(List.of(1,2),seen);
        assertEquals(2,discovery.scan(world,2,()->true,seen::add));assertEquals(1,discovery.scan(world,128,()->true,seen::add));
        assertEquals(List.of(1,2,3,4,5),seen);assertEquals(0,discovery.scan(world,128,()->false,seen::add));
        assertEquals(5,discovery.scan(world,128,()->true,seen::add));
    }
    @Test void structuralMutationRestartsOnALaterBoundedScan(){
        var discovery=new BoundedDiscovery<Integer>();var world=new ArrayList<>(List.of(1,2,3));List<Integer> seen=new ArrayList<>();
        discovery.scan(world,1,()->true,seen::add);world.add(4);
        assertEquals(0,discovery.scan(world,128,()->true,seen::add));
        assertEquals(4,discovery.scan(world,128,()->true,seen::add));assertEquals(List.of(1,1,2,3,4),seen);
    }
}
