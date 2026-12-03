package top.arcmc.amongus.gui;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.config.ProgressMode;
import top.arcmc.amongus.config.RoomSettings;
import top.arcmc.amongus.game.GameManager;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.role.RoleRegistry;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.storage.PreferenceCache;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 房间设置 GUI。
 *
 * 仅房主、仅 WAITING 阶段可修改；修改后写入房主偏好（合并延迟写库）。
 */
public final class SettingsGui {

    private static final int SIZE = 54;

    private final JavaPlugin plugin;
    private final GameManager games;
    private final Messages messages;
    private final PluginConfig config;
    private final PreferenceCache preferences;
    private final SchedulerAdapter scheduler;
    private final RoleRegistry roles;

    private MainMenuGui mainMenu;
    private RoleSettingsGui roleSettingsGui;

    public SettingsGui(JavaPlugin plugin, GameManager games, Messages messages, PluginConfig config,
                       PreferenceCache preferences, SchedulerAdapter scheduler, RoleRegistry roles) {
        this.plugin = plugin;
        this.games = games;
        this.messages = messages;
        this.config = config;
        this.preferences = preferences;
        this.scheduler = scheduler;
        this.roles = roles;
    }

    public void setMainMenu(MainMenuGui mainMenu) {
        this.mainMenu = mainMenu;
    }

    public void setRoleSettingsGui(RoleSettingsGui roleSettingsGui) {
        this.roleSettingsGui = roleSettingsGui;
    }

    public void open(Player player) {
        scheduler.runAtEntity(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            GameRoom room = games.roomOf(player.getUniqueId());
            if (room == null) {
                player.sendMessage(messages.chat("settings.not-in-room"));
                return;
            }
            if (!room.isHost(player.getUniqueId())) {
                player.sendMessage(messages.chat("settings.only-host"));
                return;
            }
            if (room.isLocked()) {
                player.sendMessage(messages.chat("settings.locked"));
                return;
            }
            player.openInventory(build(room));
        });
    }

    private Inventory build(GameRoom room) {
        GuiHolder holder = new GuiHolder(GuiType.SETTINGS);
        Inventory inventory = holder.createInventory(SIZE, messages.component("settings.title"));

        ItemStack background = ItemBuilder.of(Material.GRAY_STAINED_GLASS_PANE)
                .name(Component.empty())
                .hideAll()
                .build();
        for (int slot = 0; slot < SIZE; slot++) {
            inventory.setItem(slot, background);
        }

        RoomSettings settings = room.settings();
        GuiHolder.putButton(inventory, 10, setting(Material.FEATHER, "settings.item.move-speed",
                String.format(Locale.ROOT, "%.2f", settings.moveSpeed()), "0.01"));
        GuiHolder.putButton(inventory, 11, setting(Material.IRON_SWORD, "settings.item.kill-range",
                String.format(Locale.ROOT, "%.1f", settings.killRange()), "0.5"));
        GuiHolder.putButton(inventory, 12, setting(Material.BONE, "settings.item.kill-cooldown",
                settings.killCooldown() + "s", "5s"));
        GuiHolder.putButton(inventory, 13, setting(Material.CLOCK, "settings.item.meeting-duration",
                settings.meetingDuration() + "s", "5s"));
        GuiHolder.putButton(inventory, 14, setting(Material.BELL, "settings.item.meeting-startup-cooldown",
                settings.meetingStartupCooldown() + "s", "5s"));
        GuiHolder.putButton(inventory, 15, setting(Material.RED_DYE, "settings.item.impostor-max",
                String.valueOf(settings.impostorMax()), "1"));
        GuiHolder.putButton(inventory, 16, ItemBuilder.of(Material.STONE_BUTTON)
                .name(messages.component("settings.item.emergency-meeting-limit"))
                .lore(List.of(messages.component("settings.lore.current", "value", settings.emergencyMeetingLimit()),
                        messages.component("settings.lore.emergency-meeting-limit"),
                        messages.component("settings.lore.emergency-meeting-adjust")))
                .hideAll()
                .build());

        GuiHolder.putButton(inventory, 19, taskSetting(Material.BOOK, "settings.item.task-common",
                settings.taskCommon()));
        GuiHolder.putButton(inventory, 20, taskSetting(Material.PAPER, "settings.item.task-short",
                settings.taskShort()));
        GuiHolder.putButton(inventory, 21, taskSetting(Material.MAP, "settings.item.task-long",
                settings.taskLong()));

        GuiHolder.putButton(inventory, 22, setting(Material.COMPARATOR, "settings.item.progress-mode",
                progressName(settings.progressMode()), "1"));
        GuiHolder.putButton(inventory, 23, setting(Material.SKELETON_SKULL, "settings.item.dead-tasks",
                messages.text(settings.deadTasks() ? "settings.lore.dead-tasks-on" : "settings.lore.dead-tasks-off"), "1"));
        GuiHolder.putButton(inventory, 24, ItemBuilder.of(Material.SPYGLASS)
                .name(messages.component("settings.item.task-visual"))
                .lore(List.of(messages.component(settings.taskVisual()
                        ? "settings.lore.task-visual-on" : "settings.lore.task-visual-off")))
                .hideAll()
                .build());
        GuiHolder.putButton(inventory, 25, ItemBuilder.of(Material.WRITABLE_BOOK)
                .name(messages.component("settings.item.dead-task-auto"))
                .lore(List.of(messages.component(settings.deadTaskAuto()
                        ? "settings.lore.dead-task-auto-on" : "settings.lore.dead-task-auto-off")))
                .hideAll()
                .build());

        GuiHolder.putButton(inventory, 28, ItemBuilder.of(Material.NAME_TAG)
                .name(messages.component("settings.roles"))
                .lore(List.of(messages.component("settings.role-settings-lore")))
                .hideAll()
                .build());

        GuiHolder.putButton(inventory, 29, ItemBuilder.of(Material.PAPER)
                .name(messages.component("settings.item.public-vote-targets"))
                .lore(List.of(messages.component(settings.publicVoteTargets()
                                ? "settings.lore.public-vote-targets-on" : "settings.lore.public-vote-targets-off"),
                        messages.component("settings.lore.public-vote-targets-toggle")))
                .hideAll()
                .build());

        GuiHolder.putButton(inventory, 45, ItemBuilder.of(Material.ARROW)
                .name(messages.component("settings.back"))
                .hideAll()
                .build());
        GuiHolder.putButton(inventory, 49, ItemBuilder.of(Material.TNT)
                .name(messages.component("settings.reset-button"))
                .lore(List.of(messages.component("settings.reset-lore")))
                .hideAll()
                .build());
        GuiHolder.putButton(inventory, 53, ItemBuilder.of(Material.BARRIER)
                .name(messages.component("settings.close"))
                .hideAll()
                .build());
        return inventory;
    }

    private ItemStack setting(Material material, String nameKey, String value, String step) {
        List<Component> lore = new ArrayList<>();
        lore.add(messages.component("settings.lore.current", "value", value));
        lore.add(messages.component("settings.lore.adjust", "extra", step));
        return ItemBuilder.of(material)
                .name(messages.component(nameKey))
                .lore(lore)
                .hideAll()
                .build();
    }

    private ItemStack taskSetting(Material material, String nameKey, int value) {
        List<Component> lore = new ArrayList<>();
        lore.add(messages.component("settings.lore.current", "value", String.valueOf(value)));
        lore.add(messages.component("settings.lore.adjust", "extra", "1"));
        return ItemBuilder.of(material)
                .name(messages.component(nameKey))
                .lore(lore)
                .hideAll()
                .build();
    }

    private String progressName(ProgressMode mode) {
        return switch (mode) {
            case ALWAYS -> messages.text("settings.progress.always");
            case MEETING -> messages.text("settings.progress.meeting");
            case NEVER -> messages.text("settings.progress.never");
        };
    }

    public void handleClick(Player player, int slot, boolean rightClick, boolean shiftClick) {
        GameRoom room = games.roomOf(player.getUniqueId());
        if (room == null) {
            player.sendMessage(messages.chat("settings.not-in-room"));
            player.closeInventory();
            return;
        }
        if (!room.isHost(player.getUniqueId())) {
            player.sendMessage(messages.chat("settings.only-host"));
            player.closeInventory();
            return;
        }
        if (room.isLocked()) {
            player.sendMessage(messages.chat("settings.locked"));
            player.closeInventory();
            return;
        }

        RoomSettings settings = room.settings();
        RoomSettings updated = settings;
        int direction = rightClick ? -1 : 1;

        switch (slot) {
            case 10 -> updated = settings.withMoveSpeed(settings.moveSpeed() + direction * (shiftClick ? 0.05D : 0.01D));
            case 11 -> updated = settings.withKillRange(settings.killRange() + direction * (shiftClick ? 1.0D : 0.5D));
            case 12 -> updated = settings.withKillCooldown(settings.killCooldown() + direction * (shiftClick ? 10 : 5));
            case 13 -> updated = settings.withMeetingDuration(settings.meetingDuration() + direction * (shiftClick ? 10 : 5));
            case 14 -> updated = settings.withMeetingStartupCooldown(
                    settings.meetingStartupCooldown() + direction * (shiftClick ? 10 : 5));
            case 15 -> updated = settings.withImpostorMax(cycle(settings.impostorMax(), 1, 3, direction));
            case 16 -> updated = settings.withEmergencyMeetingLimit(settings.emergencyMeetingLimit() + direction);
            case 19 -> updated = changeTasks(settings, settings.taskCommon() + direction,
                    settings.taskShort(), settings.taskLong());
            case 20 -> updated = changeTasks(settings, settings.taskCommon(),
                    settings.taskShort() + direction, settings.taskLong());
            case 21 -> updated = changeTasks(settings, settings.taskCommon(),
                    settings.taskShort(), settings.taskLong() + direction);
            case 22 -> updated = settings.withProgressMode(cycleProgress(settings.progressMode(), direction));
            case 23 -> updated = settings.withDeadTasks(!settings.deadTasks());
            case 24 -> updated = settings.withTaskVisual(!settings.taskVisual());
            case 25 -> updated = settings.withDeadTaskAuto(!settings.deadTaskAuto());
            case 28 -> {
                if (roleSettingsGui != null) {
                    roleSettingsGui.open(player);
                }
                return;
            }
            case 29 -> updated = settings.withPublicVoteTargets(!settings.publicVoteTargets());
            case 45 -> {
                if (mainMenu != null) {
                    mainMenu.open(player);
                }
                return;
            }
            case 49 -> {
                RoomSettings defaults = config.defaultRoomSettings();
                room.setSettings(defaults);
                preferences.set(player.getUniqueId(), defaults);
                room.broadcast(messages.chat("settings.changed-reset", "player", player.getName()));
                player.sendMessage(messages.chat("settings.reset"));
                open(player);
                return;
            }
            case 53 -> {
                player.closeInventory();
                return;
            }
            default -> {
                return;
            }
        }

        announceChange(room, player, settings, updated, slot);
        room.setSettings(updated);
        preferences.set(player.getUniqueId(), updated);
        player.sendActionBar(messages.component("settings.updated"));
        open(player);
    }

    /**
     * 房主调整设置后，把“谁改了什么、改成什么”广播给房间内排队玩家。
     */
    private void announceChange(GameRoom room, Player player, RoomSettings oldSettings,
                                RoomSettings updated, int slot) {
        if (updated == null || updated.toJsonString().equals(oldSettings.toJsonString())) {
            return;
        }
        String labelKey = switch (slot) {
            case 10 -> "settings.item.move-speed";
            case 11 -> "settings.item.kill-range";
            case 12 -> "settings.item.kill-cooldown";
            case 13 -> "settings.item.meeting-duration";
            case 14 -> "settings.item.meeting-startup-cooldown";
            case 15 -> "settings.item.impostor-max";
            case 16 -> "settings.item.emergency-meeting-limit";
            case 19 -> "settings.item.task-common";
            case 20 -> "settings.item.task-short";
            case 21 -> "settings.item.task-long";
            case 22 -> "settings.item.progress-mode";
            case 23 -> "settings.item.dead-tasks";
            case 24 -> "settings.item.task-visual";
            case 25 -> "settings.item.dead-task-auto";
            case 29 -> "settings.item.public-vote-targets";
            default -> null;
        };
        if (labelKey == null) {
            return;
        }
        String value = switch (slot) {
            case 10 -> String.format(Locale.ROOT, "%.2f", updated.moveSpeed());
            case 11 -> String.format(Locale.ROOT, "%.1f", updated.killRange());
            case 12 -> updated.killCooldown() + "s";
            case 13 -> updated.meetingDuration() + "s";
            case 14 -> updated.meetingStartupCooldown() + "s";
            case 15 -> String.valueOf(updated.impostorMax());
            case 16 -> String.valueOf(updated.emergencyMeetingLimit());
            case 19 -> String.valueOf(updated.taskCommon());
            case 20 -> String.valueOf(updated.taskShort());
            case 21 -> String.valueOf(updated.taskLong());
            case 22 -> progressName(updated.progressMode());
            case 23 -> messages.text(updated.deadTasks()
                    ? "settings.lore.dead-tasks-on" : "settings.lore.dead-tasks-off");
            case 24 -> messages.text(updated.taskVisual()
                    ? "settings.lore.task-visual-on" : "settings.lore.task-visual-off");
            case 25 -> messages.text(updated.deadTaskAuto()
                    ? "settings.lore.dead-task-auto-on" : "settings.lore.dead-task-auto-off");
            case 29 -> messages.text(updated.publicVoteTargets()
                    ? "settings.lore.public-vote-targets-on" : "settings.lore.public-vote-targets-off");
            default -> "";
        };
        room.broadcast(messages.chat("settings.changed-broadcast",
                "player", player.getName(),
                "setting", messages.text(labelKey),
                "value", value));
    }

    private RoomSettings changeTasks(RoomSettings settings, int common, int shortTasks, int longTasks) {
        // 三类任务数各自独立，不再限制总数；实际分配数量由地图任务点数量决定。
        return settings.withTasks(Math.max(0, common), Math.max(0, shortTasks), Math.max(0, longTasks));
    }

    private static int cycle(int value, int min, int max, int direction) {
        int next = value + direction;
        if (next > max) {
            return min;
        }
        if (next < min) {
            return max;
        }
        return next;
    }

    private static ProgressMode cycleProgress(ProgressMode mode, int direction) {
        ProgressMode[] values = ProgressMode.values();
        int index = mode.ordinal() + direction;
        if (index < 0) {
            index = values.length - 1;
        } else if (index >= values.length) {
            index = 0;
        }
        return values[index];
    }
}
