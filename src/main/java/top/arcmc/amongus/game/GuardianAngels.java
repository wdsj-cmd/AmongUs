package top.arcmc.amongus.game;

import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.gui.GuiHolder;
import top.arcmc.amongus.gui.GuiType;
import top.arcmc.amongus.gui.ItemBuilder;
import top.arcmc.amongus.gui.VoteGui;
import top.arcmc.amongus.role.Faction;
import top.arcmc.amongus.role.GuardianAngelRole;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.util.PlayerColors;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/** 每房间一份。死亡职业与开局身份分开保存，保留大嗓门效果、任务和结算身份。 */
public final class GuardianAngels {
    private final GameRoom room;
    private final Messages messages;
    private final SchedulerAdapter scheduler;
    private final Set<PlayerGameState> rolled = new HashSet<>();
    private final Map<PlayerGameState, Angel> angels = new HashMap<>();
    private final Map<PlayerGameState, Long> displayedShields = new HashMap<>();
    private volatile int generation;

    private static final class Angel {
        final DoubleTap tap = new DoubleTap();
        long readyAt;
        long expires;
        PlayerGameState target;
        long lastSeconds = -1;
        long lastShieldSeconds = -1;
    }

    // 只计算松开后再次按下的边沿，按住 Shift 时移动或转向不会重复触发。
    static final class DoubleTap {
        private boolean down;
        private long first;
        boolean accept(boolean pressed, long now) {
            if (pressed == down) return false;
            down = pressed;
            if (!pressed) return false;
            if (first != 0 && now - first <= 350_000_000L) {
                first = 0;
                return true;
            }
            first = now;
            return false;
        }
        void reset() { down = false; first = 0; }
    }

    GuardianAngels(GameRoom room, Messages messages, SchedulerAdapter scheduler) {
        this.room = room;
        this.messages = messages;
        this.scheduler = scheduler;
    }

    synchronized boolean assign(PlayerGameState state) {
        if (!room.state().isRunning() || room.participant(state.playerId()) != state
                || !state.isDead() || state.isOffline() || state.role().faction() != Faction.CREWMATE
                || !rolled.add(state)) return false;
        var rule = room.activeSettings().roleAllocation(GuardianAngelRole.ID);
        if (angels.size() >= rule.count() || ThreadLocalRandom.current().nextInt(100) >= rule.probability()) {
            return false;
        }
        angels.put(state, new Angel());
        return true;
    }

    public synchronized boolean isAngel(PlayerGameState state) {
        return state != null && state.isDead() && state.role().faction() == Faction.CREWMATE && angels.containsKey(state);
    }

    void remind(Player player, PlayerGameState state) {
        if (isAngel(state) && room.state().isRunning()) {
            var timing = room.activeSettings().guardianTiming();
            player.sendMessage(messages.chat("guardian.assigned", "duration", timing.shieldSeconds(),
                    "cooldown", timing.cooldownSeconds()));
        }
    }

    private boolean active(PlayerGameState state) {
        return room.state() == GameState.PLAYING && isAngel(state) && !state.isOffline()
                && room.participant(state.playerId()) == state && room.roleWithActiveAbilities(state).isPresent();
    }

    public void input(Player player, boolean pressed) {
        PlayerGameState owner = room.participant(player.getUniqueId());
        int current;
        synchronized (this) {
            if (room.state() != GameState.PLAYING || !isAngel(owner) || owner.isOffline()
                    || !angels.get(owner).tap.accept(pressed, System.nanoTime())) return;
            current = generation;
        }
        scheduler.runAtEntity(player, () -> open(player, owner, current, 0));
    }

    private boolean valid(Player player, PlayerGameState owner, int current) {
        return current == generation && room.state() == GameState.PLAYING && isAngel(owner)
                && !owner.isOffline() && owner.player() == player && room.participant(owner.playerId()) == owner
                && player.getGameMode() == GameMode.SPECTATOR;
    }

    private Component rejection(PlayerGameState owner, long now) {
        if (!active(owner)) return messages.chat("guardian.disabled");
        long seconds = remaining(angels.get(owner).readyAt, now);
        return seconds == 0 ? null : messages.chat("guardian.cooldown", "seconds", seconds);
    }

    private static long remaining(long until, long now) {
        return Math.max(0, (until - now + 999L) / 1000L);
    }

    private void open(Player player, PlayerGameState owner, int current, int page) {
        Component reason;
        synchronized (this) {
            if (!valid(player, owner, current)) return;
            reason = rejection(owner, System.currentTimeMillis());
        }
        if (reason != null) {
            player.sendMessage(reason);
            return;
        }
        var top = player.getOpenInventory().getTopInventory();
        if (top.getType() != InventoryType.CRAFTING && !(top.getHolder() instanceof GuiHolder h
                && h.type() == GuiType.GUARDIAN)) return;
        List<Player> candidates = room.participantStates().stream()
                .filter(s -> !s.isDead() && !s.isOffline()).map(PlayerGameState::player)
                .filter(java.util.Objects::nonNull).sorted(Comparator.comparing(Player::getName)).toList();
        if (candidates.isEmpty()) return;
        int index = Math.min(page, (candidates.size() - 1) / 45);
        Menu menu = new Menu(owner, current, index);
        GuiHolder holder = new GuiHolder(GuiType.GUARDIAN, menu);
        var inventory = holder.createInventory(54, messages.component("guardian.title"));
        Component hint = messages.component("guardian.select", "duration", room.activeSettings().guardianTiming().shieldSeconds());
        for (int i = index * 45; i < Math.min(candidates.size(), (index + 1) * 45); i++) {
            Player target = candidates.get(i);
            PlayerGameState state = room.participant(target.getUniqueId());
            if (state == null) continue;
            int slot = i % 45;
            menu.targets.put(slot, state);
            GuiHolder.putButton(inventory, slot, VoteGui.candidateHead(target, PlayerColors.label(state.markerColor()), hint));
        }
        if (index > 0) GuiHolder.putButton(inventory, 45, ItemBuilder.of(Material.ARROW)
                .name(messages.component("settings.role-previous")).build());
        if (candidates.size() > (index + 1) * 45) GuiHolder.putButton(inventory, 53, ItemBuilder.of(Material.ARROW)
                .name(messages.component("settings.role-next")).build());
        GuiHolder.putButton(inventory, 49, ItemBuilder.of(Material.BARRIER)
                .name(messages.component("meeting.close")).build());
        player.openInventory(inventory);
    }

    public final class Menu {
        private final PlayerGameState owner;
        private final int current;
        private final int page;
        private final Map<Integer, PlayerGameState> targets = new HashMap<>();

        private Menu(PlayerGameState owner, int current, int page) {
            this.owner = owner;
            this.current = current;
            this.page = page;
        }

        public void click(Player player, int slot) {
            if (!player.getUniqueId().equals(owner.playerId())) return;
            var inventory = player.getOpenInventory().getTopInventory();
            if (!(inventory.getHolder() instanceof GuiHolder h) || h.payload() != this
                    || slot < 0 || slot >= inventory.getSize() || inventory.getItem(slot) == null) return;
            scheduler.runAtEntity(player, () -> {
                if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof GuiHolder shown)
                        || shown.payload() != this) return;
                if (slot == 45 || slot == 53) {
                    open(player, owner, current, page + (slot == 45 ? -1 : 1));
                    return;
                }
                PlayerGameState target = targets.get(slot);
                if (target != null) {
                    Component result = cast(player, owner, current, target, System.currentTimeMillis());
                    if (result != null) player.sendMessage(result);
                }
                player.closeInventory();
            });
        }
    }

    private synchronized Component cast(Player player, PlayerGameState owner, int current, PlayerGameState target, long now) {
        if (!valid(player, owner, current)) return null;
        Component reason = rejection(owner, now);
        if (reason != null) return reason;
        Player recipient = target.player();
        if (room.participant(target.playerId()) != target || recipient == null || target.isOffline() || target.isDead()) {
            return messages.chat("guardian.unavailable");
        }
        for (Angel other : angels.values()) {
            if (other.target == target && other.expires > now) return messages.chat("guardian.duplicate");
        }
        Angel angel = angels.get(owner);
        var timing = room.activeSettings().guardianTiming();
        // 冷却可以短于护盾持续时间。改选目标后原护盾立即失效。
        angel.target = target;
        angel.expires = now + timing.shieldSeconds() * 1000L;
        angel.readyAt = now + timing.cooldownSeconds() * 1000L;
        angel.lastSeconds = -1;
        return messages.chat("guardian.cast", "player", recipient.getName(), "duration", timing.shieldSeconds());
    }

    // 与击杀提交共用锁，防止两名伪装者同时命中时重复消耗同一层护盾。
    synchronized PlayerGameState absorb(PlayerGameState target, long now) {
        for (var entry : angels.entrySet()) {
            Angel angel = entry.getValue();
            if (angel.target != target) continue;
            boolean protectedNow = angel.expires > now && active(entry.getKey());
            angel.target = null;
            angel.expires = 0;
            angel.lastShieldSeconds = -1;
            if (protectedNow) return entry.getKey();
        }
        return null;
    }

    synchronized void disconnect(PlayerGameState state) {
        displayedShields.remove(state);
        Angel own = angels.get(state);
        if (own != null) {
            own.tap.reset();
            own.target = null;
        }
        for (Angel angel : angels.values()) {
            if (angel.target == state) {
                angel.target = null;
                angel.lastSeconds = -1;
            }
        }
    }

    public synchronized void interrupt() {
        generation++;
        for (Angel angel : angels.values()) {
            angel.tap.reset();
            angel.target = null;
        }
    }

    public void onCommunicationsDown() {
        List<PlayerGameState> owners;
        synchronized (this) {
            interrupt();
            owners = List.copyOf(angels.keySet());
        }
        for (PlayerGameState owner : owners) {
            Player player = owner.player();
            if (player == null) continue;
            scheduler.runAtEntity(player, () -> {
                if (player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() instanceof GuiHolder h
                        && h.payload() instanceof Menu menu && menu.owner == owner && menu.current != generation) {
                    player.closeInventory();
                }
            });
        }
    }

    synchronized void clear() {
        generation++;
        angels.clear();
        displayedShields.clear();
        rolled.clear();
    }

    private long protectionSeconds(PlayerGameState target, long now) {
        for (var entry : angels.entrySet()) {
            Angel angel = entry.getValue();
            if (angel.target == target && angel.expires > now && active(entry.getKey())) {
                return remaining(angel.expires, now);
            }
        }
        return 0;
    }

    public synchronized boolean needsRefresh(PlayerGameState state, long now) {
        if (state.isOffline() || room.state() != GameState.PLAYING) return false;
        if (!state.isDead()) {
            long seconds = protectionSeconds(state, now);
            if (seconds == 0) return displayedShields.remove(state) != null;
            Long previous = displayedShields.put(state, seconds);
            return previous == null || previous != seconds;
        }
        displayedShields.remove(state);
        Angel angel = angels.get(state);
        if (angel == null) return false;
        long seconds = remaining(angel.readyAt, now);
        long shieldSeconds = angel.target == null ? 0 : remaining(angel.expires, now);
        if (seconds == angel.lastSeconds && shieldSeconds == angel.lastShieldSeconds) return false;
        angel.lastSeconds = seconds;
        angel.lastShieldSeconds = shieldSeconds;
        return true;
    }

    public synchronized List<Component> sidebar(PlayerGameState state) {
        if (room.state() != GameState.PLAYING) return List.of();
        if (!state.isDead()) {
            long seconds = protectionSeconds(state, System.currentTimeMillis());
            return seconds > 0 ? List.of(messages.component("guardian.sidebar-shield", "seconds", seconds)) : List.of();
        }
        if (!isAngel(state)) return List.of();
        if (!active(state)) return List.of(messages.component("guardian.sidebar-disabled"));
        Angel angel = angels.get(state);
        long now = System.currentTimeMillis();
        long seconds = remaining(angel.readyAt, now);
        Component cooldown = messages.component(seconds == 0 ? "guardian.sidebar-ready" : "guardian.sidebar-cooldown",
                "seconds", seconds);
        Player target = angel.target == null ? null : angel.target.player();
        if (target == null || angel.expires <= now) return List.of(cooldown);
        return List.of(cooldown, messages.component("guardian.sidebar-target", "player", target.getName(),
                "seconds", remaining(angel.expires, now)));
    }
}
