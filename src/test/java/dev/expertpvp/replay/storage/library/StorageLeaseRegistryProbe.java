package dev.expertpvp.replay.storage.library;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.UUID;

/** Pure child JVM lock probe; no Minecraft/client/Gradle launch. */
public final class StorageLeaseRegistryProbe {
    public static void main(String[] args)throws Exception{
        Path root=Path.of(args[0]);String operation=args[1];UUID id=UUID.fromString(args[2]);
        var registry=new StorageLeaseRegistry();
        if(operation.equals("UNCERTAIN_AFTER_CLOSE")){
            registry=new StorageLeaseRegistry((path,options)->FileChannel.open(path,options),(path,channel)->{
                channel.close();if(path.getFileName().toString().startsWith("record-"))throw new IOException("Actual channel closed, then close receipt failed");
            });
            var gate=registry.tryGate(root);if(gate==null)throw new AssertionError("Fixture gate busy");
            var token=registry.tryRecord(gate,id,StorageLeaseRegistry.Mode.READ);gate.close();
            try{token.close();throw new AssertionError("Missing first close failure");}catch(StorageLeaseRegistry.LeaseException expected){if(expected.code()!=StorageModel.Code.CLOSE_UNCERTAIN)throw expected;}
            if(token.confirmedClosed()||!token.closeUncertain())throw new AssertionError("Failed close falsely acknowledged");
            try{token.close();throw new AssertionError("No-op close falsely acknowledged uncertain OS close");}catch(StorageLeaseRegistry.LeaseException expected){if(expected.code()!=StorageModel.Code.CLOSE_UNCERTAIN)throw expected;}
            try(var check=registry.tryGate(root)){if(check==null||registry.tryRecord(check,id,StorageLeaseRegistry.Mode.WRITE)!=null)throw new AssertionError("Uncertain entry lost JVM protection");}
            System.out.println("PASS_UNCERTAIN_PROTECTION_RETAINED");return;
        }
        var gate=registry.tryGate(root);
        if(gate==null){System.out.println("BUSY");return;}
        try(gate){
            if(operation.equals("GATE")){System.out.println("ACQUIRED");return;}
            var token=operation.equals("EXCLUSIVE_REVIEW")?registry.probeExclusiveReview(gate,id)
                :registry.tryRecord(gate,id,StorageLeaseRegistry.Mode.valueOf(operation));
            if(token==null){System.out.println("BUSY");return;}
            try(token){System.out.println("ACQUIRED");}
        }
    }
}
