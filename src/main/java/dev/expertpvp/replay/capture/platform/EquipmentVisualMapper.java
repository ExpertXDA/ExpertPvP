package dev.expertpvp.replay.capture.platform;

import dev.expertpvp.replay.model.EprjModel.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Predicate;

/** Copies only visible item selectors; never serializes ItemStack/NBT, lore, books, containers or URLs. */
public final class EquipmentVisualMapper {
    public record Result(EquipmentDescriptor descriptor,long fidelityMask){}
    private static final Set<String> ALLOWED_PATCH_KEYS=Set.of("minecraft:damage","minecraft:max_damage","minecraft:dyed_color","minecraft:trim",
        "minecraft:enchantment_glint_override","minecraft:item_model","minecraft:custom_model_data");
    private EquipmentVisualMapper(){}
    public static Result copy(ItemStack stack,Predicate<Identifier> resourcePresent){
        if(stack==null||stack.isEmpty())return new Result(null,0);
        String itemKey=key(BuiltInRegistries.ITEM.getKey(stack.getItem()));
        if(itemKey==null)return new Result(null,Fidelity.UNKNOWN_EQUIPMENT.bit()|Fidelity.UNSUPPORTED_COMPONENTS.bit());
        long flags=0;int count=0;
        // Only inspect the changed component's type. Unsupported component values are never traversed.
        for(var entry:stack.getComponentsPatch().entrySet()){
            if(++count>128){flags|=Fidelity.UNSUPPORTED_COMPONENTS.bit();break;}
            String component=key(BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(entry.getKey()));
            if(component==null||!ALLOWED_PATCH_KEYS.contains(component))flags|=Fidelity.UNSUPPORTED_COMPONENTS.bit();
        }
        Integer damage=stack.get(DataComponents.DAMAGE),maxDamage=stack.get(DataComponents.MAX_DAMAGE);
        if(damage!=null&&damage<0||maxDamage!=null&&maxDamage<0){damage=null;maxDamage=null;flags|=Fidelity.UNSUPPORTED_COMPONENTS.bit();}
        var dye=stack.get(DataComponents.DYED_COLOR);Integer rgb=dye==null?null:dye.rgb()&0xFFFFFF;
        Trim trim=null;var rawTrim=stack.get(DataComponents.TRIM);
        if(rawTrim!=null){
            String material=rawTrim.material().unwrapKey().map(k->key(k.identifier())).orElse(null);
            String pattern=rawTrim.pattern().unwrapKey().map(k->key(k.identifier())).orElse(null);
            if(material==null||pattern==null)flags|=Fidelity.UNSUPPORTED_COMPONENTS.bit();else trim=new Trim(material,pattern);
        }
        Identifier model=stack.get(DataComponents.ITEM_MODEL);String itemModel=key(model);
        if(model!=null){
            if(itemModel==null)flags|=Fidelity.UNSUPPORTED_COMPONENTS.bit();
            else if(!resourcePresent.test(Identifier.fromNamespaceAndPath(model.getNamespace(),"items/"+model.getPath()+".json")))flags|=Fidelity.MISSING_RESOURCE.bit();
        }
        CustomModel custom=null;var rawCustom=stack.get(DataComponents.CUSTOM_MODEL_DATA);
        if(rawCustom!=null){
            boolean valid=rawCustom.floats().size()<=64&&rawCustom.flags().size()<=64&&rawCustom.strings().size()<=64&&rawCustom.colors().size()<=64;
            if(valid){
                for(Float value:rawCustom.floats())if(value==null||!Float.isFinite(value)){valid=false;break;}
                for(Boolean value:rawCustom.flags())if(value==null){valid=false;break;}
                for(Integer value:rawCustom.colors())if(value==null){valid=false;break;}
                for(String value:rawCustom.strings())if(value==null||value.length()>128||value.getBytes(StandardCharsets.UTF_8).length>128){valid=false;break;}
            }
            if(valid)custom=new CustomModel(rawCustom.floats(),rawCustom.flags(),rawCustom.strings(),rawCustom.colors());else flags|=Fidelity.UNSUPPORTED_COMPONENTS.bit();
        }
        return new Result(new EquipmentDescriptor(itemKey,stack.getCount(),damage,maxDamage,rgb,trim,stack.hasFoil(),itemModel,custom),flags);
    }
    private static String key(Identifier key){if(key==null)return null;String text=key.toString();return text.length()<=256&&text.getBytes(StandardCharsets.UTF_8).length<=256?text:null;}
}
