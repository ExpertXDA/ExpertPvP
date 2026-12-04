package dev.expertpvp.replay.capture;

import dev.expertpvp.replay.model.EprjModel.*;
import dev.expertpvp.replay.storage.*;
import java.util.*;

/** Bounded client-owned IDs. Definitions enter FIFO before any command using the new id. */
final class CaptureDictionary implements AutoCloseable {
    @FunctionalInterface interface Publisher {boolean publish(FrameType type,Payload payload,long bytes);}
    private record StateKey(String key,Map<String,String> properties){StateKey{properties=Map.copyOf(properties);}}
    private record TypeKey(String key,String adapter,int version,long caps){ }
    private final Map<StateKey,Integer> blocks=new HashMap<>();
    private final Map<TypeKey,Integer> types=new HashMap<>();
    private final Map<EquipmentDescriptor,Integer> equipment=new HashMap<>();
    private final ByteBudget.Account ownership;private final Publisher publisher;private long bytes,equipmentBytes;
    CaptureDictionary(ByteBudget budget,Publisher publisher){ownership=budget.account();this.publisher=publisher;}
    private void admit(long amount)throws EprjException{if(amount>8L*1024*1024-bytes)throw new EprjException("MEMORY_LIMIT","Capture dictionaries exceed 8 MiB");ownership.grow(amount);bytes+=amount;}
    int block(String key,Map<String,String> properties)throws EprjException{
        resource(key);if(properties==null||properties.size()>64)throw new IllegalArgumentException("Block property cap");
        for(var p:properties.entrySet())text(p.getKey(),128);for(var p:properties.entrySet())text(p.getValue(),128);
        StateKey value=new StateKey(key,properties);Integer known=blocks.get(value);if(known!=null)return known;
        if(blocks.size()>=65535)throw new EprjException("MEMORY_LIMIT","Block dictionary count cap");
        if(blocks.isEmpty()&&(!key.equals("minecraft:air")||!properties.isEmpty()))throw new IllegalArgumentException("AIR must be first dictionary id");
        int id=blocks.size()+1;long cost=256+CaptureCost.string(key);for(var p:properties.entrySet())cost+=128+CaptureCost.string(p.getKey())+CaptureCost.string(p.getValue());admit(cost);
        BlockDefinition definition=new BlockDefinition(id,key,value.properties());
        if(!publisher.publish(FrameType.BLOCK_DICTIONARY,new BlockDictionary(List.of(definition)),cost+128))return 0;
        blocks.put(value,id);return id;
    }
    int type(String key,String adapter,int version,long caps)throws EprjException{
        resource(key);resource(adapter);if(version<1||(caps&~127L)!=0)throw new IllegalArgumentException("Invalid type adapter");
        TypeKey value=new TypeKey(key,adapter,version,caps);Integer known=types.get(value);if(known!=null)return known;
        if(types.size()>=4096)throw new EprjException("MEMORY_LIMIT","Type dictionary count cap");int id=types.size()+1;long cost=256+CaptureCost.string(key)+CaptureCost.string(adapter);admit(cost);
        if(!publisher.publish(FrameType.ENTITY_TYPE_DICTIONARY,new TypeDictionary(List.of(new TypeDefinition(id,key,adapter,version,caps))),cost+128))return 0;
        types.put(value,id);return id;
    }
    int equipment(EquipmentDescriptor descriptor)throws EprjException{
        Objects.requireNonNull(descriptor);resource(descriptor.itemKey());if(descriptor.count()<1)throw new IllegalArgumentException("Equipment count");
        CustomModel custom=descriptor.customModel();if(custom!=null){if(custom.floats().size()>64||custom.flags().size()>64||custom.strings().size()>64||custom.colors().size()>64)throw new IllegalArgumentException("Custom model cap");for(String s:custom.strings())text(s,128);}
        Integer known=equipment.get(descriptor);if(known!=null)return known;if(equipment.size()>=65535)throw new EprjException("MEMORY_LIMIT","Equipment count cap");
        long cost=CaptureCost.equipment(descriptor);if(cost>16384||cost>4L*1024*1024-equipmentBytes)throw new EprjException("MEMORY_LIMIT","Equipment descriptor admission cap");admit(cost);equipmentBytes+=cost;int id=equipment.size()+1;
        if(!publisher.publish(FrameType.EQUIPMENT_DICTIONARY,new EquipmentDictionary(List.of(new EquipmentDefinition(id,descriptor))),cost+128))return 0;
        equipment.put(descriptor,id);return id;
    }
    static void text(String value,int cap){if(value==null||value.length()>cap)throw new IllegalArgumentException("Capture string cap");}
    static void resource(String key){text(key,256);if(!key.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")||key.contains(".."))throw new IllegalArgumentException("Invalid capture resource key");}
    public void close(){blocks.clear();types.clear();equipment.clear();ownership.close();}
}
