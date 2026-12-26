package top.arcmc.amongus.gui;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.game.MeetingManager;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.util.Text;

import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;

/**
 * 会议投票 GUI（箱子）。
 *
 * Holder 的 payload 是 MeetingManager，GuiListener 据此路由点击。
 */
public final class VoteGui {

    public static final int SLOT_SKIP = 49;
    public static final int SLOT_CLOSE = 53;

    private final Messages messages;
    private final SchedulerAdapter scheduler;

    public VoteGui(Messages messages, SchedulerAdapter scheduler) {
        this.messages = messages;
        this.scheduler = scheduler;
    }

    public void open(Player player, MeetingManager manager) {
        scheduler.runAtEntity(player, () -> {
            if (!player.isOnline() || !manager.isActive()) {
                return;
            }
            player.openInventory(build(manager));
        });
    }

    private Inventory build(MeetingManager manager) {
        GuiHolder holder = new GuiHolder(GuiType.VOTE, manager);
        Inventory inventory = holder.createInventory(54, messages.component("meeting.vote-title"));

        ItemStack background = ItemBuilder.of(Material.BLACK_STAINED_GLASS_PANE)
                .name(Component.empty())
                .hideAll()
                .build();
        for (int slot = 0; slot < 54; slot++) {
            inventory.setItem(slot, background);
        }

        for (Map.Entry<Integer, UUID> entry : manager.candidateSlots().entrySet()) {
            Player candidate = Bukkit.getPlayer(entry.getValue());
            if (candidate == null) {
                continue;
            }
            GuiHolder.putButton(inventory, entry.getKey(), candidateHead(candidate, manager.candidateColor(entry.getValue()),
                    messages.component("meeting.vote-item-lore")));
        }

        GuiHolder.putButton(inventory, SLOT_SKIP, ItemBuilder.of(Material.BARRIER)
                .name(messages.component("meeting.skip"))
                .lore(List.of(messages.component("meeting.skip-lore")))
                .hideAll()
                .build());
        GuiHolder.putButton(inventory, SLOT_CLOSE, ItemBuilder.of(Material.GRAY_DYE)
                .name(messages.component("meeting.close"))
                .hideAll()
                .build());
        return inventory;
    }

    /** 投票和守护选人共用同一套名字、帽色与头颅样式。 */
    public static ItemStack candidateHead(Player candidate, Component color, Component action) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        if (head.getItemMeta() instanceof SkullMeta meta) {
            try {
                meta.setOwnerProfile(candidate.getPlayerProfile());
            } catch (RuntimeException ignored) {
                // 离线模式/无档案时使用默认头颅
            }
            meta.displayName(Text.upright(Text.parse("<white>" + candidate.getName())));
            List<Component> lore = new ArrayList<>();
            if (!color.equals(Component.empty())) {
                lore.add(Text.upright(color));
            }
            lore.add(Text.upright(action));
            meta.lore(lore);
            head.setItemMeta(meta);
        }
        return head;
    }
}
