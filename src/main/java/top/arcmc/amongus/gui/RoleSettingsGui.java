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
    private static final int ROLES_PER_FACTION_PER_PAGE = 8;

    private final GameManager games;
    private final Messages messages;
    private final RoleRegistry roles;
    private final SchedulerAdapter scheduler;
    private final PreferenceCache preferences;

    private record Control(Role role, boolean probability) {}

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
        List<Role> impostors = factionRoles(Faction.IMPOSTOR);
        List<Role> crewmates = factionRoles(Faction.CREWMATE);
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
        if ((index + 1) * ROLES_PER_FACTION_PER_PAGE < Math.max(impostors.size(), crewmates.size())) {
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

    private List<Role> factionRoles(Faction faction) {
        return roles.roles().stream().filter(role -> role.faction() == faction).toList();
    }

    private ItemStack factionHeader(Material material, String name) {
        return ItemBuilder.of(material).name(messages.component("settings.role-faction", "faction", name))
                .hideAll().build();
    }

    private ItemStack navigation(String message) {
        return ItemBuilder.of(Material.ARROW).name(messages.component(message)).hideAll().build();
    }

    private void addRoles(Inventory inventory, Map<Integer, Control> controls, RoomSettings settings,
                          List<Role> factionRoles, int page, int column, Material material) {
        int first = page * ROLES_PER_FACTION_PER_PAGE;
        for (int i = first; i < Math.min(first + ROLES_PER_FACTION_PER_PAGE, factionRoles.size()); i++) {
            Role role = factionRoles.get(i);
            int offset = i - first;
            int slot = 9 + offset / 2 * 9 + column + offset % 2 * 2;
            if (role == roles.baseRole(role.faction())) {
                var lore = new ArrayList<>(role.description());
                lore.add(messages.component("settings.role-base"));
                inventory.setItem(slot, ItemBuilder.of(material).name(role.displayName()).lore(lore).hideAll().build());
                continue;
            }
            Control count = new Control(role, false);
            Control probability = new Control(role, true);
            RoleAllocation allocation = settings.roleAllocation(role.id());
            controls.put(slot, count);
            controls.put(slot + 1, probability);
            GuiHolder.putButton(inventory, slot, controlItem(count, allocation, material));
            GuiHolder.putButton(inventory, slot + 1, controlItem(probability, allocation, Material.COMPARATOR));
        }
    }

    private ItemStack controlItem(Control control, RoleAllocation allocation, Material material) {
        List<Component> lore = new ArrayList<>();
        if (!control.probability()) {
            lore.addAll(control.role().description());
        }
        lore.add(messages.component("settings.role-count", "value", allocation.count()));
        lore.add(messages.component("settings.role-probability", "value", allocation.probability()));
        lore.add(messages.component(control.probability() ? "settings.role-edit-probability" : "settings.role-edit-count"));
        Component name = control.role().displayName().append(Component.space())
                .append(messages.component(control.probability() ? "settings.role-probability-label" : "settings.role-count-label"));
        return ItemBuilder.of(material).name(name).lore(lore).hideAll().build();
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
        RoleAllocation original = settings.roleAllocation(role.id());
        int step = (click.isRightClick() ? -1 : 1) * (click.isShiftClick() ? 10 : 1);
        RoleAllocation updated = control.probability()
                ? new RoleAllocation(original.count(), original.probability() + step)
                : new RoleAllocation(original.count() + step, original.probability());
        if (updated.equals(original)) {
            return;
        }
        RoomSettings changed = settings.withRoleAllocation(role.id(), updated);
        preferences.set(player.getUniqueId(), changed);
        room.setSettings(changed);
        String roleName = Text.plain(role.displayName());
        room.broadcast(messages.chat("settings.changed-role", "player", player.getName(), "role", roleName,
                "count", updated.count(), "probability", updated.probability()));
        player.sendActionBar(messages.component("settings.updated"));
        Inventory inventory = holder.getInventory();
        for (var entry : page.controls().entrySet()) {
            if (entry.getValue().role() == role) {
                int refreshSlot = entry.getKey();
                Material material = inventory.getItem(refreshSlot).getType();
                inventory.setItem(refreshSlot, controlItem(entry.getValue(), updated, material));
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
