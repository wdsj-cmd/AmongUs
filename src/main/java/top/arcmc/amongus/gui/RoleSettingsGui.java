package top.arcmc.amongus.gui;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.RoomSettings;
import top.arcmc.amongus.config.RoomSettings.RoleAllocation;
import top.arcmc.amongus.config.RoomSettings.GuardianTiming;
import top.arcmc.amongus.config.RoomSettings.ShiftTiming;
import top.arcmc.amongus.role.ShapeshifterRole;
import top.arcmc.amongus.role.GuardianAngelRole;
import top.arcmc.amongus.game.GameManager;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.role.Faction;
import top.arcmc.amongus.role.Role;
import top.arcmc.amongus.role.RoleRegistry;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.storage.PreferenceCache;
import top.arcmc.amongus.util.Text;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 职业设置子菜单。
 */
public final class RoleSettingsGui {

    private static final int SIZE = 54;
    private static final int CONTROLS_PER_FACTION_PER_PAGE = 16;

    private final GameManager games;
    private final Messages messages;
    private final RoleRegistry roles;
    private final SchedulerAdapter scheduler;
    private final PreferenceCache preferences;

    private enum Field {
        COUNT("settings.role-count-label"),
        PROBABILITY("settings.role-probability-label"),
        COOLDOWN("settings.guardian-cooldown-label"),
        DURATION("settings.shift-duration-label"),
        CAST("settings.shift-cast-label"),
        SHIELD("settings.guardian-shield-label");

        final String label;
        Field(String label) { this.label = label; }
    }

    private record Control(Role role, Field field) {
        boolean timing() { return field != Field.COUNT && field != Field.PROBABILITY; }
    }

    private record Page(int index, Map<Integer, Control> controls) {}

    private SettingsGui settingsGui;

    public RoleSettingsGui(GameManager games, Messages messages, RoleRegistry roles, SchedulerAdapter scheduler,
                           PreferenceCache preferences) {
        this.games = games;
        this.messages = messages;
        this.roles = roles;
        this.scheduler = scheduler;
        this.preferences = preferences;
    }

    public void setSettingsGui(SettingsGui settingsGui) {
        this.settingsGui = settingsGui;
    }

    public void open(Player player) {
        open(player, 0);
    }

    private void open(Player player, int page) {
        scheduler.runAtEntity(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            GameRoom room = editableRoom(player);
            if (room != null) {
                player.openInventory(build(room.settings(), page));
            }
        });
    }

    private Inventory build(RoomSettings settings, int index) {
        List<Control> impostors = factionControls(Faction.IMPOSTOR);
        List<Control> crewmates = factionControls(Faction.CREWMATE);
        Map<Integer, Control> controls = new HashMap<>();
        GuiHolder holder = new GuiHolder(GuiType.ROLE_SETTINGS, new Page(index, controls));
        Inventory inventory = holder.createInventory(SIZE, messages.component("settings.roles-title"));

        ItemStack background = ItemBuilder.of(Material.GRAY_STAINED_GLASS_PANE)
                .name(Component.empty())
                .hideAll()
                .build();
        for (int slot = 0; slot < SIZE; slot++) {
            inventory.setItem(slot, background);
        }

        inventory.setItem(1, factionHeader(Material.RED_BANNER, "伪装者"));
        inventory.setItem(7, factionHeader(Material.CYAN_BANNER, "普通人"));
        addRoles(inventory, controls, settings, impostors, index, 0, Material.RED_DYE);
        addRoles(inventory, controls, settings, crewmates, index, 5, Material.CYAN_DYE);

        if (index > 0) {
            GuiHolder.putButton(inventory, 45, navigation("settings.role-previous"));
        }
        if ((index + 1) * CONTROLS_PER_FACTION_PER_PAGE < Math.max(impostors.size(), crewmates.size())) {
            GuiHolder.putButton(inventory, 53, navigation("settings.role-next"));
        }
        inventory.setItem(48, ItemBuilder.of(Material.PAPER)
                .name(messages.component("settings.role-allocation-note"))
                .lore(messages.list("settings.role-allocation-help"))
                .hideAll()
                .build());
        GuiHolder.putButton(inventory, 49, navigation("settings.role-back"));
        GuiHolder.putButton(inventory, 50, ItemBuilder.of(Material.BARRIER)
                .name(messages.component("settings.close"))
                .hideAll()
                .build());
        return inventory;
    }

    private List<Control> factionControls(Faction faction) {
        List<Control> controls = new ArrayList<>();
        for (Role role : roles.roles()) {
            if (role.faction() != faction) continue;
            controls.add(new Control(role, Field.COUNT));
            controls.add(new Control(role, Field.PROBABILITY));
            if (GuardianAngelRole.ID.equals(role.id())) {
                controls.add(new Control(role, Field.COOLDOWN));
                controls.add(new Control(role, Field.SHIELD));
            } else if (ShapeshifterRole.ID.equals(role.id())) {
                controls.add(new Control(role, Field.DURATION));
                controls.add(new Control(role, Field.COOLDOWN));
                controls.add(new Control(role, Field.CAST));
            }
        }
        return controls;
    }

    private ItemStack factionHeader(Material material, String name) {
        return ItemBuilder.of(material).name(messages.component("settings.role-faction", "faction", name))
                .hideAll().build();
    }

    private ItemStack navigation(String message) {
        return ItemBuilder.of(Material.ARROW).name(messages.component(message)).hideAll().build();
    }

    private void addRoles(Inventory inventory, Map<Integer, Control> controls, RoomSettings settings,
                          List<Control> factionControls, int page, int column, Material material) {
        int first = page * CONTROLS_PER_FACTION_PER_PAGE;
        for (int i = first; i < Math.min(first + CONTROLS_PER_FACTION_PER_PAGE, factionControls.size()); i++) {
            Control control = factionControls.get(i);
            Role role = control.role();
            int offset = i - first;
            int slot = 9 + offset / 4 * 9 + column + offset % 4;
            if (role == roles.baseRole(role.faction())) {
                if (control.field() == Field.PROBABILITY) continue;
                var lore = new ArrayList<>(role.description());
                lore.add(messages.component("settings.role-base"));
                inventory.setItem(slot, ItemBuilder.of(material).name(role.displayName()).lore(lore).hideAll().build());
                continue;
            }
            controls.put(slot, control);
            GuiHolder.putButton(inventory, slot, controlItem(control, settings));
        }
    }

    private ItemStack controlItem(Control control, RoomSettings settings) {
        Role role = control.role();
        RoleAllocation allocation = settings.roleAllocation(role.id());
        Field field = control.field();
        List<Component> lore = new ArrayList<>();
        if (field == Field.COUNT) lore.addAll(role.description());
        if (!control.timing()) {
            lore.add(messages.component("settings.role-count", "value", allocation.count()));
            lore.add(messages.component(role.assignedOnDeath() ? "settings.death-probability" : "settings.role-probability",
                    "value", allocation.probability()));
        }
        if (GuardianAngelRole.ID.equals(role.id())) {
            var timing = settings.guardianTiming();
            lore.add(messages.component("settings.guardian-cooldown", "seconds", timing.cooldownSeconds()));
            lore.add(messages.component("settings.guardian-shield", "seconds", timing.shieldSeconds()));
        } else if (ShapeshifterRole.ID.equals(role.id())) {
            var timing = settings.shiftTiming();
            lore.add(messages.component("settings.shift-duration", "seconds", timing.durationSeconds()));
            lore.add(messages.component("settings.guardian-cooldown", "seconds", timing.cooldownSeconds()));
            lore.add(messages.component("settings.shift-cast", "seconds", timing.castSeconds()));
        }
        if (control.timing()) {
            lore.add(messages.component("settings.guardian-time-range", "min", field == Field.COOLDOWN || field == Field.CAST ? 0 : 1,
                    "max", ShapeshifterRole.ID.equals(role.id()) ? ShiftTiming.MAX_SECONDS : GuardianTiming.MAX_SECONDS));
            lore.add(messages.component("settings.guardian-edit-time"));
        } else {
            lore.add(messages.component(field == Field.PROBABILITY ? "settings.role-edit-probability" : "settings.role-edit-count"));
        }
        Material icon = switch (field) {
            case COOLDOWN -> Material.CLOCK;
            case DURATION -> Material.ECHO_SHARD;
            case CAST -> Material.SAND;
            case SHIELD -> Material.SHIELD;
            case PROBABILITY -> Material.COMPARATOR;
            case COUNT -> role.assignedOnDeath() ? Material.FEATHER
                    : role.faction() == Faction.CREWMATE ? Material.CYAN_DYE : Material.RED_DYE;
        };
        Component name = role.displayName().append(Component.space()).append(messages.component(field.label));
        return ItemBuilder.of(icon).name(name).lore(lore).hideAll().build();
    }

    public void handleClick(Player player, GuiHolder holder, int slot, ClickType click) {
        if ((click != ClickType.LEFT && click != ClickType.RIGHT
                && click != ClickType.SHIFT_LEFT && click != ClickType.SHIFT_RIGHT)
                || !(holder.payload() instanceof Page page)) {
            return;
        }
        if (slot == 49) {
            if (settingsGui != null) {
                settingsGui.open(player);
            }
            return;
        }
        if (slot == 50) {
            scheduler.runAtEntity(player, player::closeInventory);
            return;
        }
        if (slot == 45 && page.index() > 0) {
            open(player, page.index() - 1);
            return;
        }
        if (slot == 53 && holder.getInventory().getItem(slot).getType() == Material.ARROW) {
            open(player, page.index() + 1);
            return;
        }
        Control control = page.controls().get(slot);
        if (control == null) {
            return;
        }
        GameRoom room = editableRoom(player);
        if (room == null) {
            scheduler.runAtEntity(player, player::closeInventory);
            return;
        }
        RoomSettings settings = room.settings();
        Role role = control.role();
        int step = (click.isRightClick() ? -1 : 1) * (click.isShiftClick() ? 10 : 1);
        RoomSettings changed;
        Component notice;
        if (control.timing() && ShapeshifterRole.ID.equals(role.id())) {
            ShiftTiming old = settings.shiftTiming();
            ShiftTiming updated = new ShiftTiming(
                    old.durationSeconds() + (control.field() == Field.DURATION ? step : 0),
                    old.cooldownSeconds() + (control.field() == Field.COOLDOWN ? step : 0),
                    old.castSeconds() + (control.field() == Field.CAST ? step : 0));
            if (updated.equals(old)) return;
            changed = settings.withShiftTiming(updated);
            notice = messages.chat("settings.changed-shift-time", "player", player.getName(),
                    "duration", updated.durationSeconds(), "cooldown", updated.cooldownSeconds(), "cast", updated.castSeconds());
        } else if (control.timing()) {
            GuardianTiming old = settings.guardianTiming();
            boolean cooldown = control.field() == Field.COOLDOWN;
            GuardianTiming updated = cooldown
                    ? new GuardianTiming(old.cooldownSeconds() + step, old.shieldSeconds())
                    : new GuardianTiming(old.cooldownSeconds(), old.shieldSeconds() + step);
            if (updated.equals(old)) return;
            changed = settings.withGuardianTiming(updated);
            notice = messages.chat("settings.changed-guardian-time", "player", player.getName(),
                    "cooldown", updated.cooldownSeconds(), "duration", updated.shieldSeconds());
        } else {
            RoleAllocation original = settings.roleAllocation(role.id());
            RoleAllocation updated = control.field() == Field.PROBABILITY
                    ? new RoleAllocation(original.count(), original.probability() + step)
                    : new RoleAllocation(original.count() + step, original.probability());
            if (updated.equals(original)) return;
            changed = settings.withRoleAllocation(role.id(), updated);
            notice = messages.chat("settings.changed-role", "player", player.getName(), "role", Text.plain(role.displayName()),
                    "count", updated.count(), "probability", updated.probability());
        }
        preferences.set(player.getUniqueId(), changed);
        room.setSettings(changed);
        room.broadcast(notice);
        player.sendActionBar(messages.component("settings.updated"));
        Inventory inventory = holder.getInventory();
        for (var entry : page.controls().entrySet()) {
            if (entry.getValue().role() == role) {
                int refreshSlot = entry.getKey();
                inventory.setItem(refreshSlot, controlItem(entry.getValue(), changed));
            }
        }
    }

    private GameRoom editableRoom(Player player) {
        GameRoom room = games.roomOf(player.getUniqueId());
        if (room == null) {
            player.sendMessage(messages.chat("settings.not-in-room"));
        } else if (!room.isHost(player.getUniqueId())) {
            player.sendMessage(messages.chat("settings.only-host"));
        } else if (room.isLocked()) {
            player.sendMessage(messages.chat("settings.locked"));
        } else {
            return room;
        }
        return null;
    }
}
