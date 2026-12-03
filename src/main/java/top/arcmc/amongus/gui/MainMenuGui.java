package top.arcmc.amongus.gui;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.game.GameManager;
import top.arcmc.amongus.game.GameRoom;
import top.arcmc.amongus.map.AmongusMap;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;
import top.arcmc.amongus.util.Text;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 选图 / 排队主菜单（54 格）。
 *
 * Folia：打开、刷新、点击都在玩家实体调度器上执行。
 */
public final class MainMenuGui {

    private static final int SIZE = 54;
    private static final int MAPS_PER_PAGE = 45;
    private static final int MAX_NAME_LINE_LENGTH = 40;
    private static final int SLOT_ENQUEUE = 45;
    private static final int SLOT_PREVIOUS = 46;
    private static final int SLOT_SETTINGS = 47;
    private static final int SLOT_LEAVE = 49;
    private static final int SLOT_STATUS = 51;
    private static final int SLOT_NEXT = 52;
    private static final int SLOT_HELP = 53;

    private final JavaPlugin plugin;
    private final GameManager games;
    private final Messages messages;
    private final SchedulerAdapter scheduler;
    private final PluginConfig config;

    private final Map<UUID, MenuPage> pages = new ConcurrentHashMap<>();
    private final Map<UUID, TaskHandle> refreshTasks = new ConcurrentHashMap<>();

    private record MenuPage(int index, int count, Map<Integer, String> mapIds) {}

    private SettingsGui settingsGui;

    public MainMenuGui(JavaPlugin plugin, GameManager games, Messages messages,
                       SchedulerAdapter scheduler, PluginConfig config) {
        this.plugin = plugin;
        this.games = games;
        this.messages = messages;
        this.scheduler = scheduler;
        this.config = config;
    }

    public void setSettingsGui(SettingsGui settingsGui) {
        this.settingsGui = settingsGui;
    }

    public void open(Player player) {
        open(player, 0);
    }

    private void open(Player player, int pageIndex) {
        scheduler.runAtEntity(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            player.openInventory(build(player, pageIndex));
            startRefreshTask(player);
        });
    }

    public String mapIdAt(UUID playerId, int slot) {
        MenuPage page = pages.get(playerId);
        return page == null ? null : page.mapIds().get(slot);
    }

    public Inventory build(Player player) {
        return build(player, 0);
    }

    private Inventory build(Player player, int requestedPage) {
        GuiHolder holder = new GuiHolder(GuiType.MAIN_MENU);
        Inventory inventory = holder.createInventory(SIZE, messages.component("menu.title"));

        ItemStack background = ItemBuilder.of(Material.WHITE_STAINED_GLASS_PANE)
                .name(Component.empty())
                .hideAll()
                .build();
        for (int slot = 0; slot < SIZE; slot++) {
            inventory.setItem(slot, background);
        }

        UUID playerId = player.getUniqueId();
        String selectedId = games.selection(playerId);
        Map<Integer, String> slotMap = new HashMap<>();
        List<GameRoom> rooms = games.rooms();
        int pageCount = Math.max(1, Math.ceilDiv(rooms.size(), MAPS_PER_PAGE));
        int pageIndex = Math.clamp(requestedPage, 0, pageCount - 1);
        int first = pageIndex * MAPS_PER_PAGE;
        List<GameRoom> pageRooms = rooms.subList(first, Math.min(first + MAPS_PER_PAGE, rooms.size()));
        for (int slot = 0; slot < pageRooms.size(); slot++) {
            GameRoom room = pageRooms.get(slot);
            GuiHolder.putButton(inventory, slot, mapIcon(playerId, room, selectedId));
            slotMap.put(slot, room.map().id());
        }
        pages.put(playerId, new MenuPage(pageIndex, pageCount, Map.copyOf(slotMap)));

        GuiHolder.putButton(inventory, SLOT_ENQUEUE, enqueueButton(player, selectedId));
        GuiHolder.putButton(inventory, SLOT_SETTINGS, settingsButton());
        GuiHolder.putButton(inventory, SLOT_LEAVE, leaveButton(player));
        GuiHolder.putButton(inventory, SLOT_STATUS, statusButton());
        GuiHolder.putButton(inventory, SLOT_HELP, helpButton());
        if (pageIndex > 0) {
            GuiHolder.putButton(inventory, SLOT_PREVIOUS, pageButton("menu.previous-page", pageIndex, pageCount));
        }
        if (pageIndex + 1 < pageCount) {
            GuiHolder.putButton(inventory, SLOT_NEXT, pageButton("menu.next-page", pageIndex + 2, pageCount));
        }
        return inventory;
    }

    private ItemStack pageButton(String message, int pageNumber, int pageCount) {
        return ItemBuilder.of(Material.ARROW)
                .name(messages.component(message))
                .lore(List.of(messages.component("menu.page-number", "page", pageNumber, "pages", pageCount)))
                .hideAll()
                .build();
    }

    private ItemStack mapIcon(UUID playerId, GameRoom room, String selectedId) {
        AmongusMap map = room.map();
        int people = room.displayPlayerCount();
        int amount = people <= 0 ? 1 : Math.min(people, 99);

        List<Component> lore = new ArrayList<>();
        if (room.isQueued(playerId)) {
            lore.add(messages.component("menu.queued-here"));
        } else if (room.isLocked()) {
            lore.add(messages.component("menu.running", "count", String.valueOf(people)));
        } else if (map.id().equals(selectedId)) {
            lore.add(messages.component("menu.selected"));
        } else {
            lore.add(messages.component("menu.click-select"));
        }

        if (!room.isLocked() && people > 0) {
            lore.add(messages.component("menu.queue-count", "count", String.valueOf(people)));
        }

        UUID hostId = room.hostId();
        Player host = hostId == null ? null : Bukkit.getPlayer(hostId);
        List<String> players = room.roomPlayerNames();
        if (host != null && host.isOnline()) {
            lore.add(messages.component("menu.host", "player", host.getName()));
            players.remove(host.getName());
        }
        // 参考 MeowsHideAndSeek：房主单独一行，其余玩家名字按 40 字符折行显示。
        lore.addAll(nameLines(players));

        if (!room.isLocked() && people < requiredMin(room)) {
            lore.add(messages.component("menu.not-enough"));
        }

        return ItemBuilder.of(map.icon())
                .name(map.displayName())
                .lore(lore)
                .amount(amount)
                .maxStackSize(99)
                .glow(people > 0)
                .hideAll()
                .build();
    }

    private ItemStack enqueueButton(Player player, String selectedId) {
        UUID playerId = player.getUniqueId();
        GameRoom active = games.gameOf(playerId);
        if (active != null) {
            return ItemBuilder.of(Material.GRAY_BANNER)
                    .name(messages.component("menu.match-here"))
                    .lore(List.of(messages.component("queue.already-in-match")))
                    .hideAll()
                    .build();
        }

        GameRoom current = games.roomOf(playerId);

        boolean canHostStart = current != null
                && current.isHost(playerId)
                && !current.isLocked()
                && current.map().id().equals(selectedId)
                && current.onlineQueuedCount() >= requiredMin(current);

        if (canHostStart) {
            return ItemBuilder.of(Material.DIAMOND)
                    .name(messages.component("menu.start-now"))
                    .lore(List.of(
                            messages.component("menu.queue-count", "count", String.valueOf(current.onlineQueuedCount())),
                            messages.component("start.pending")
                    ))
                    .glow(true)
                    .hideAll()
                    .build();
        }

        boolean queued = current != null && current.isQueued(playerId);
        Material material = queued ? Material.GRAY_BANNER : Material.LIME_BANNER;

        List<Component> lore = new ArrayList<>();
        if (queued) {
            lore.add(messages.component("menu.queued-here"));
        } else {
            lore.add(messages.component("menu.enqueue-lore"));
        }

        return ItemBuilder.of(material)
                .name(messages.component("menu.enqueue"))
                .lore(lore)
                .hideAll()
                .build();
    }

    private ItemStack settingsButton() {
        return ItemBuilder.of(Material.COMPARATOR)
                .name(messages.component("menu.settings"))
                .lore(List.of(messages.component("menu.settings-lore")))
                .hideAll()
                .build();
    }

    private ItemStack leaveButton(Player player) {
        UUID playerId = player.getUniqueId();
        boolean inMatch = games.gameOf(playerId) != null;
        GameRoom current = games.roomOf(playerId);
        boolean inQueue = current != null && current.isQueued(playerId);
        return ItemBuilder.of((inQueue || inMatch) ? Material.BARRIER : Material.GRAY_STAINED_GLASS_PANE)
                .name(messages.component("menu.leave"))
                .lore(List.of(messages.component("menu.leave-lore")))
                .hideAll()
                .build();
    }

    private ItemStack statusButton() {
        return ItemBuilder.of(Material.PAPER)
                .name(messages.component("menu.status"))
                .lore(List.of(messages.component("menu.status-lore")))
                .hideAll()
                .build();
    }

    private ItemStack helpButton() {
        return ItemBuilder.of(Material.BOOK)
                .name(messages.component("menu.help"))
                .lore(messages.list("command.help"))
                .hideAll()
                .build();
    }

    public void handleClick(Player player, int slot) {
        if (slot < 0 || slot >= SIZE) {
            return;
        }

        // 对局中只允许“离开对局”
        if (games.gameOf(player.getUniqueId()) != null && slot != SLOT_LEAVE) {
            player.sendActionBar(messages.chat("queue.already-in-match"));
            reopen(player);
            return;
        }

        String mapId = mapIdAt(player.getUniqueId(), slot);
        if (mapId != null) {
            GameRoom room = games.room(mapId);
            if (room != null && games.select(player, mapId)) {
                player.sendActionBar(messages.chat("select.ok", "map", Text.plain(room.map().displayName())));
            }
            reopen(player);
            return;
        }

        switch (slot) {
            case SLOT_ENQUEUE -> handleEnqueue(player);
            case SLOT_SETTINGS -> handleSettings(player);
            case SLOT_LEAVE -> handleLeave(player);
            case SLOT_STATUS -> sendStatus(player);
            case SLOT_HELP -> sendHelp(player);
            case SLOT_PREVIOUS, SLOT_NEXT -> changePage(player, slot == SLOT_PREVIOUS ? -1 : 1);
            default -> {
            }
        }
    }

    private void changePage(Player player, int direction) {
        MenuPage page = pages.get(player.getUniqueId());
        if (page == null) {
            return;
        }
        int target = page.index() + direction;
        if (target >= 0 && target < page.count()) {
            open(player, target);
        }
    }

    private void handleEnqueue(Player player) {
        UUID playerId = player.getUniqueId();
        GameRoom current = games.roomOf(playerId);
        String selectedId = games.selection(playerId);

        if (current != null
                && current.isHost(playerId)
                && !current.isLocked()
                && current.map().id().equals(selectedId)
                && current.onlineQueuedCount() >= requiredMin(current)) {
            boolean started = current.startMatch(false);
            player.sendMessage(started ? messages.chat("start.launching") : messages.chat("start.busy"));
            if (started) {
                player.closeInventory();
            } else {
                reopen(player);
            }
            return;
        }

        if (selectedId == null) {
            player.sendActionBar(messages.chat("queue.no-selection"));
            reopen(player);
            return;
        }

        GameRoom.QueueResult result = games.enqueueSelected(player);
        switch (result) {
            case SUCCESS -> {
            }
            case MAP_BUSY -> player.sendActionBar(messages.chat("queue.map-locked"));
            case FULL -> player.sendActionBar(messages.chat("queue.full"));
            case ALREADY_QUEUED -> player.sendActionBar(messages.chat("queue.already"));
            case ALREADY_IN_MATCH -> player.sendActionBar(messages.chat("queue.already-in-match"));
        }
        reopen(player);
    }

    private void handleSettings(Player player) {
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
            player.sendMessage(messages.chat("menu.settings-locked"));
            return;
        }
        if (settingsGui != null) {
            settingsGui.open(player);
        }
    }

    private void handleLeave(Player player) {
        GameRoom active = games.gameOf(player.getUniqueId());
        if (active != null) {
            active.handleQuit(player);
            player.sendMessage(messages.chat("game.left"));
            player.closeInventory();
            return;
        }
        boolean removed = games.cancelQueue(player);
        player.sendMessage(removed ? messages.chat("queue.left") : messages.chat("queue.not-in"));
        reopen(player);
    }

    public void sendStatus(Player player) {
        GameRoom room = games.roomOf(player.getUniqueId());
        if (room == null) {
            player.sendMessage(messages.chat("game.none"));
            return;
        }
        UUID hostId = room.hostId();
        Player host = hostId == null ? null : Bukkit.getPlayer(hostId);
        player.sendMessage(messages.chat("debug.status-room",
                "map", Text.plain(room.map().displayName()),
                "state", room.state().name(),
                "queued", String.valueOf(room.onlineQueuedCount()),
                "host", host == null ? "-" : host.getName()));
    }

    public void sendHelp(Player player) {
        for (Component line : messages.list("command.help")) {
            player.sendMessage(line);
        }
    }

    private void startRefreshTask(Player player) {
        UUID playerId = player.getUniqueId();
        if (refreshTasks.containsKey(playerId)) {
            return;
        }
        TaskHandle handle = scheduler.runAtEntityTimer(player, () -> {
            if (!player.isOnline() || !isViewingMenu(player)) {
                stopRefreshTask(playerId);
                return;
            }
            refreshInPlace(player);
        }, 20L, 20L);
        if (handle != null) {
            refreshTasks.put(playerId, handle);
        }
    }

    private void refreshInPlace(Player player) {
        Inventory current = player.getOpenInventory().getTopInventory();
        if (!(current.getHolder() instanceof GuiHolder holder) || holder.type() != GuiType.MAIN_MENU) {
            return;
        }
        Inventory fresh = build(player, currentPageIndex(player.getUniqueId()));
        for (int slot = 0; slot < SIZE; slot++) {
            current.setItem(slot, fresh.getItem(slot));
        }
        if (fresh.getHolder() instanceof GuiHolder updated) {
            holder.copyButtonsFrom(updated);
        }
    }

    private void reopen(Player player) {
        open(player, currentPageIndex(player.getUniqueId()));
    }

    private int currentPageIndex(UUID playerId) {
        MenuPage page = pages.get(playerId);
        return page == null ? 0 : page.index();
    }

    private boolean isViewingMenu(Player player) {
        return player.getOpenInventory().getTopInventory().getHolder() instanceof GuiHolder holder
                && holder.type() == GuiType.MAIN_MENU;
    }

    public void stopRefreshTask(UUID playerId) {
        TaskHandle handle = refreshTasks.remove(playerId);
        if (handle != null) {
            handle.cancel();
        }
    }

    public void forget(UUID playerId) {
        stopRefreshTask(playerId);
        pages.remove(playerId);
    }

    public void shutdown() {
        for (UUID playerId : new ArrayList<>(refreshTasks.keySet())) {
            stopRefreshTask(playerId);
        }
        for (UUID playerId : new ArrayList<>(pages.keySet())) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && player.isOnline()) {
                scheduler.runAtEntity(player, () -> {
                    if (player.isOnline() && isViewingMenu(player)) {
                        player.closeInventory();
                    }
                });
            }
        }
        refreshTasks.clear();
        pages.clear();
    }

    private static List<Component> nameLines(List<String> names) {
        if (names.isEmpty()) {
            return List.of();
        }
        List<Component> lines = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String name : names) {
            if (current.length() == 0) {
                current.append(name);
            } else if (current.length() + 1 + name.length() > MAX_NAME_LINE_LENGTH) {
                lines.add(nameLine(current.toString()));
                current.setLength(0);
                current.append(name);
            } else {
                current.append(' ').append(name);
            }
        }
        if (current.length() > 0) {
            lines.add(nameLine(current.toString()));
        }
        return lines;
    }

    private static Component nameLine(String text) {
        return Component.text(text, NamedTextColor.GRAY);
    }

    private int requiredMin(GameRoom room) {
        return Math.max(config.minPlayers(), room.map().minPlayers());
    }
}
