package dev.expertpvp.platform;

import dev.expertpvp.config.ClientConfig;
import dev.expertpvp.core.ClientState;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.scores.DisplaySlot;
import java.util.ArrayList;
import java.util.List;

/** Minecraft-version-specific reads. No actions or outgoing packets. */
public final class Minecraft12111Adapter {
    private static final EquipmentSlot[] ARMOR = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
    private long lastSlow, lastFps;
    private float smoothedFps;

    public void update(Minecraft mc, ClientState state, ClientConfig c, long now) {
        if (mc.player == null || mc.level == null) { state.clear(); return; }
        state.present = true;
        state.health = mc.player.getHealth(); state.maxHealth = mc.player.getMaxHealth();
        state.absorption = mc.player.getAbsorptionAmount(); state.attack = mc.player.getAttackStrengthScale(0);
        for (int i = 0; i < ARMOR.length; i++) state.armor[i] = mc.player.getItemBySlot(ARMOR[i]);
        state.hunger = mc.player.getFoodData().getFoodLevel();
        state.saturation = mc.player.getFoodData().getSaturationLevel();
        state.lowestDurability = Math.min(durability(mc.player.getMainHandItem()), durability(mc.player.getOffhandItem()));
        for (var item : state.armor) state.lowestDurability = Math.min(state.lowestDurability, durability(item));
        if (now - lastSlow >= 100) {
            lastSlow = now;
            state.effects = new ArrayList<>(mc.player.getActiveEffects());
            state.effects.sort(java.util.Comparator.comparing(e -> e.getEffect().value().getDescriptionId()));
            var connection = mc.getConnection();
            var info = connection == null ? null : connection.getPlayerInfo(mc.player.getUUID());
            state.ping = info == null || mc.getSingleplayerServer()!=null ? -1 : info.getLatency();
            var chat=mc.gui.getChat();
            var lines=((dev.expertpvp.mixin.ChatComponentAccessor)chat).expertpvp$visibleLines();
            boolean focused=chat.isChatFocused();int count=0;
            if(mc.options.chatVisibility().get()!=net.minecraft.world.entity.player.ChatVisiblity.HIDDEN){
                int limit=Math.min(lines.size(),chat.getLinesPerPage());
                for(int i=0;i<limit;i++)if(focused||mc.gui.getGuiTicks()-lines.get(i).addedTime()<200)count=i+1;
            }
            state.chatWidth=net.minecraft.client.gui.components.ChatComponent.getWidth(mc.options.chatWidth().get())+8;
            double lineHeight=9*(mc.options.chatLineSpacing().get()+1)*mc.options.chatScale().get();
            state.chatHeight=(int)Math.ceil((focused?chat.getLinesPerPage():count)*lineHeight);
        }
        if (now - lastFps >= c.refreshMillis) {
            lastFps = now;
            int fps = mc.getFps();
            smoothedFps = smoothedFps == 0 || !c.smoothFps ? fps : smoothedFps * .65f + fps * .35f;
            state.fps = Math.round(smoothedFps);
        }
    }

    private static float durability(net.minecraft.world.item.ItemStack item) {
        return item.isEmpty() || !item.isDamageableItem() || item.getMaxDamage() <= 0
            ? Float.POSITIVE_INFINITY : Math.clamp(1 - item.getDamageValue() / (float)item.getMaxDamage(), 0, 1);
    }

    public List<String> scoreboard(Minecraft mc) {
        if (mc.level == null) return List.of();
        var board = mc.level.getScoreboard();
        var objective = board.getDisplayObjective(DisplaySlot.SIDEBAR);
        if (objective == null) return List.of();
        List<String> lines = new ArrayList<>();
        lines.add(objective.getDisplayName().getString());
        for (var entry : board.listPlayerScores(objective)) {
            if (lines.size() >= 16) break;
            if (entry.isHidden()) continue;
            var team = board.getPlayersTeam(entry.owner());
            String name = entry.owner();
            if (entry.display() != null) name = entry.display().getString();
            if (team != null) name = team.getPlayerPrefix().getString() + name + team.getPlayerSuffix().getString();
            lines.add(name);
        }
        return lines;
    }
}
