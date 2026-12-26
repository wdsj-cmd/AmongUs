package top.arcmc.amongus.game;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.util.Vector3f;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;

import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.gui.GuiHolder;
import top.arcmc.amongus.gui.GuiType;
import top.arcmc.amongus.gui.ItemBuilder;
import top.arcmc.amongus.gui.VoteGui;
import top.arcmc.amongus.packet.ShiftAppearance;
import top.arcmc.amongus.packet.VirtualEntity;
import top.arcmc.amongus.packet.VirtualEntityManager;
import top.arcmc.amongus.role.Faction;
import top.arcmc.amongus.role.ShapeshifterRole;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;
import top.arcmc.amongus.util.PlayerColors;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 变形只改变旁观者收到的外观。击杀、投票、队友和任务仍使用原来的 PlayerGameState。 */
public final class Shapeshifters {
    private final GameRoom room;
    private final JavaPlugin plugin;
    private final Messages messages;
    private final PluginConfig config;
    private final SchedulerAdapter scheduler;
    private final VirtualEntityManager entities;
    private final Map<UUID, Shift> shifts = new ConcurrentHashMap<>();
    private final Map<PlayerGameState, Long> cooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, Long> recovery = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastUse = new HashMap<>();
    private volatile int generation;

    private static final class Shift {
        final PlayerGameState owner;
        final PlayerGameState target;
        final PluginConfig.ShiftDelays delays;
        volatile ShiftAppearance appearance;
        volatile long deadline;
        long lastSecond = -1;
        TaskHandle timer;
        volatile VirtualEntity trace;
        long nextTrace;
        boolean revertAnnounced;

        Shift(PlayerGameState owner, PlayerGameState target, long deadline, PluginConfig.ShiftDelays delays) {
            this.owner = owner;
            this.target = target;
            this.deadline = deadline;
            this.delays = delays;
        }
    }

    Shapeshifters(GameRoom room, JavaPlugin plugin, Messages messages, PluginConfig config,
                  SchedulerAdapter scheduler, VirtualEntityManager entities) {
        this.room = room;
        this.plugin = plugin;
        this.messages = messages;
        this.config = config;
        this.scheduler = scheduler;
        this.entities = entities;
    }

    public boolean hasShifts() { return !shifts.isEmpty(); }

    public void onChunkUnsent(Player viewer, org.bukkit.World world, long chunkKey) {
        for (Shift shift : shifts.values()) {
            VirtualEntity trace = shift.trace;
            if (trace == null) continue;
            Location at = trace.location();
            if (world == at.getWorld() && org.bukkit.Chunk.getChunkKey(at) == chunkKey) trace.destroyFor(viewer);
        }
    }

    public boolean locked(UUID id) {
        if (room.state() != GameState.PLAYING) return false;
        return locked(id, System.currentTimeMillis());
    }

    private boolean locked(UUID id, long now) {
        Shift shift = shifts.get(id);
        return now < recovery.getOrDefault(id, 0L) || (shift != null
                && (shift.appearance == null || now >= shift.deadline - shift.delays.revertWindup()));
    }

    public ShiftAppearance appearance(UUID owner) {
        Shift shift = shifts.get(owner);
        return shift == null ? null : shift.appearance;
    }

    public ShiftAppearance appearanceForEntity(int entityId) {
        for (Shift shift : shifts.values()) {
            ShiftAppearance skin = shift.appearance;
            if (skin != null && skin.entityId() == entityId) return skin;
        }
        return null;
    }

    private boolean alive(PlayerGameState state) {
        return state != null && room.participant(state.playerId()) == state && !state.isDead()
                && !state.isOffline() && state.player() != null;
    }

    private boolean eligible(PlayerGameState owner) {
        return room.state() == GameState.PLAYING && alive(owner)
                && room.roleWithActiveAbilities(owner).filter(role -> ShapeshifterRole.ID.equals(role.id())).isPresent();
    }

    private boolean hidden(UUID id) {
        return room.ventManager().isVenting(id) || room.cameraManager().isWatching(id);
    }

    public synchronized void use(Player player) {
        UUID id = player.getUniqueId();
        PlayerGameState owner = room.participant(id);
        if (!eligible(owner) || owner.player() != player || hidden(id)) return;
        long now = System.currentTimeMillis();
        if (now - lastUse.getOrDefault(id, 0L) < 200L) return;
        lastUse.put(id, now);
        Shift current = shifts.get(id);
        if (current != null && current.appearance == null) {
            stop(current, now, true);
        } else if (locked(id, now)) {
            return;
        } else if (current != null) {
            requestRevert(current, now);
        } else if (cooldownSeconds(owner, now) > 0) {
            player.sendMessage(messages.chat("shapeshifter.cooldown", "seconds", cooldownSeconds(owner, now)));
        } else {
            open(player, owner, 0);
        }
    }

    private void requestRevert(Shift shift, long now) {
        shift.deadline = Math.min(shift.deadline, now + shift.delays.revertWindup());
        tick(shift, now);
    }

    private void open(Player player, PlayerGameState owner, int requestedPage) {
        var candidates = room.participantStates().stream().filter(s -> s != owner && alive(s))
                .map(PlayerGameState::player).filter(java.util.Objects::nonNull)
                .sorted(Comparator.comparing(Player::getName)).toList();
        if (candidates.isEmpty()) {
            player.sendMessage(messages.chat("shapeshifter.unavailable"));
            return;
        }
        int page = Math.max(0, Math.min(requestedPage, (candidates.size() - 1) / 45));
        Menu menu = new Menu(owner, generation, page);
        var inventory = new GuiHolder(GuiType.SHAPESHIFTER, menu).createInventory(54, messages.component("shapeshifter.title"));
        var timing = room.activeSettings().shiftTiming();
        var hint = messages.component("shapeshifter.select", "cast", timing.castSeconds(), "duration", timing.durationSeconds());
        for (int i = page * 45; i < Math.min(candidates.size(), (page + 1) * 45); i++) {
            Player target = candidates.get(i);
            PlayerGameState state = room.participant(target.getUniqueId());
            if (state == null) continue;
            int slot = i % 45;
            menu.targets.put(slot, state);
            GuiHolder.putButton(inventory, slot, VoteGui.candidateHead(target, PlayerColors.label(state.markerColor()), hint));
        }
        if (page > 0) GuiHolder.putButton(inventory, 45, ItemBuilder.of(Material.ARROW)
                .name(messages.component("settings.role-previous")).build());
        if ((page + 1) * 45 < candidates.size()) GuiHolder.putButton(inventory, 53, ItemBuilder.of(Material.ARROW)
                .name(messages.component("settings.role-next")).build());
        GuiHolder.putButton(inventory, 49, ItemBuilder.of(Material.BARRIER).name(messages.component("meeting.close")).build());
        player.openInventory(inventory);
    }

    public final class Menu {
        private final PlayerGameState owner;
        private final int epoch;
        private final int page;
        private final Map<Integer, PlayerGameState> targets = new HashMap<>();
        private Menu(PlayerGameState owner, int epoch, int page) {
            this.owner = owner;
            this.epoch = epoch;
            this.page = page;
        }
        public void click(Player player, int slot) {
            if (owner.player() != player) return;
            scheduler.runAtEntity(player, () -> {
                if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof GuiHolder holder)
                        || holder.payload() != this || !holder.hasButton(slot)) return;
                if (epoch != generation || !eligible(owner) || hidden(owner.playerId())) {
                    player.closeInventory();
                    return;
                }
                if (slot == 45 || slot == 53) {
                    open(player, owner, page + (slot == 45 ? -1 : 1));
                    return;
                }
                player.closeInventory();
                if (targets.containsKey(slot)) begin(player, owner, targets.get(slot), epoch, System.currentTimeMillis());
            });
        }
    }

    private synchronized void begin(Player player, PlayerGameState owner, PlayerGameState target, int epoch, long now) {
        if (epoch != generation || !eligible(owner) || owner.player() != player || hidden(owner.playerId())
                || shifts.containsKey(owner.playerId()) || locked(owner.playerId(), now) || cooldownSeconds(owner, now) > 0) return;
        if (target == owner || !alive(target)) {
            player.sendMessage(messages.chat("shapeshifter.unavailable"));
            return;
        }
        Shift shift = new Shift(owner, target, now + room.activeSettings().shiftTiming().castSeconds() * 1000L,
                config.shiftDelays());
        shifts.put(owner.playerId(), shift);
        shift.timer = scheduler.runAtEntityTimer(player, () -> tick(shift, System.currentTimeMillis()), 1, 1);
        if (shift.timer == null || shift.timer.isCancelled()) {
            stop(shift, now, false);
            return;
        }
        tick(shift, now);
    }

    private synchronized void tick(Shift shift, long now) {
        try {
            advance(shift, now);
        } catch (RuntimeException failure) {
            // 即使外观转换失败，也不能让玩家一直处于前摇或保持错误的外观。
            stop(shift, now, false);
            recovery.remove(shift.owner.playerId());
            plugin.getLogger().log(java.util.logging.Level.WARNING, "变形失败，已清理技能状态", failure);
        }
    }

    private void advance(Shift shift, long now) {
        UUID id = shift.owner.playerId();
        if (shifts.get(id) != shift) return;
        if (!eligible(shift.owner)) {
            stop(shift, now, false);
            return;
        }
        Player player = shift.owner.player();
        if (player == null) return;
        if (shift.appearance == null) {
            Player target = shift.target.player();
            if (!alive(shift.target) || target == null || hidden(id)) {
                stop(shift, now, true);
                return;
            }
            if (now < shift.deadline) {
                long left = remaining(shift.deadline, now);
                long duration = Math.max(1, room.activeSettings().shiftTiming().castSeconds() * 1000L);
                int filled = (int) Math.clamp(12 - (shift.deadline - now) * 12 / duration, 0, 12);
                player.sendActionBar(messages.component("shapeshifter.casting", "player", target.getName(), "seconds", left)
                        .append(Component.text(" " + "▰".repeat(filled), net.kyori.adventure.text.format.NamedTextColor.LIGHT_PURPLE))
                        .append(Component.text("▱".repeat(12 - filled), net.kyori.adventure.text.format.NamedTextColor.GRAY)));
                if (shift.lastSecond != left) {
                    shift.lastSecond = left;
                    refresh(shift.owner);
                }
                return;
            }
            int duration = room.activeSettings().shiftTiming().durationSeconds();
            Location ground = room.cameraManager().groundedBodyLocation(player.getLocation());
            if (ground == null) {
                stop(shift, now, true);
                player.sendMessage(messages.chat("shapeshifter.ground"));
                return;
            }
            var appearance = new ShiftAppearance(player.getEntityId(), target, shift.target.markerColor());
            shift.trace = createTrace(ground, shift.owner.markerColor());
            shift.deadline = now + duration * 1000L;
            recovery.put(id, now + shift.delays.transformRecovery());
            shift.appearance = appearance;
            shift.lastSecond = -1;
            recoveryHint(player, shift.delays.transformRecovery());
            resync(player, true, true);
            player.sendMessage(messages.chat("shapeshifter.transformed", "player", target.getName(), "seconds", duration));
        }
        if (now >= shift.deadline) {
            stop(shift, now, true);
            return;
        }
        if (!shift.revertAnnounced && now >= shift.deadline - shift.delays.revertWindup()) {
            shift.revertAnnounced = true;
            if (!hidden(id)) player.sendActionBar(messages.component("shapeshifter.reverting"));
        }
        if (now >= shift.nextTrace) {
            shift.nextTrace = now + 350L;
            refreshTrace(shift);
        }
        if (shift.lastSecond != remaining(shift.deadline, now)) {
            shift.lastSecond = remaining(shift.deadline, now);
            refresh(shift.owner);
        }
    }

    // 用压扁的染色皮革帽作蜕皮，无碰撞、不可拾取，也不会写入世界存档。
    private VirtualEntity createTrace(Location ground, int rgb) {
        return entities.create(EntityTypes.ITEM_DISPLAY, ground.clone().add(0, 0.085, 0), List.of(
                new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(1.15F, 0.18F, 1.15F)),
                new EntityData<>(23, EntityDataTypes.ITEMSTACK, SpigotConversionUtil.fromBukkitItemStack(GameRoom.colorHelmet(rgb)))));
    }

    private void refreshTrace(Shift shift) {
        VirtualEntity trace = shift.trace;
        Location center = trace.location();
        var dust = new Particle.DustOptions(org.bukkit.Color.fromRGB(shift.owner.markerColor()), 1.05F);
        for (PlayerGameState state : room.participantStates()) {
            Player viewer = state.player();
            if (viewer == null || state.isOffline()) continue;
            scheduler.runAtEntity(viewer, () -> {
                if (trace.isDestroyed() || shifts.get(shift.owner.playerId()) != shift || state.player() != viewer) return;
                if (room.state() != GameState.PLAYING || room.participant(state.playerId()) != state
                        || !canSeeTrace(viewer, state, center)) {
                    trace.destroyFor(viewer);
                    return;
                }
                synchronized (trace) {
                    if (trace.isDestroyed()) return;
                    trace.spawnFor(viewer);
                    viewer.spawnParticle(Particle.DUST, center, 5, 0.24, 0.03, 0.24, 0, dust, true);
                }
            });
        }
    }

    private boolean canSeeTrace(Player viewer, PlayerGameState state, Location center) {
        if (viewer.getWorld() != center.getWorld() || !viewer.isChunkSent(org.bukkit.Chunk.getChunkKey(center))) return false;
        Location eye = viewer.getEyeLocation();
        var direction = center.toVector().subtract(eye.toVector());
        double distance = direction.length();
        if (distance > 32 || (!state.isDead() && (!room.visionController().allowsDistance(state.role().faction(), distance * distance)
                || (state.role().faction() == Faction.CREWMATE && room.sabotage().lightsDown() && distance > 4)))) return false;
        if (distance < 0.01) return true;
        direction.normalize();
        if (scheduler.isFolia() && !org.bukkit.Bukkit.isOwnedByCurrentRegion(center)) return false;
        return !room.sabotage().blocksDoorSight(eye.toVector(), direction, distance)
                && viewer.getWorld().rayTraceBlocks(eye, direction, distance, org.bukkit.FluidCollisionMode.NEVER, true) == null;
    }

    private static long remaining(long deadline, long now) {
        return Math.max(0, (deadline - now + 999L) / 1000L);
    }

    public long cooldownSeconds(PlayerGameState state, long now) {
        return remaining(cooldowns.getOrDefault(state, 0L), now);
    }

    public Component sidebar(PlayerGameState state) {
        if (!ShapeshifterRole.ID.equals(state.role().id()) || state.isDead() || room.state() != GameState.PLAYING) return null;
        Shift shift = shifts.get(state.playerId());
        long now = System.currentTimeMillis();
        if (shift == null) {
            long left = cooldownSeconds(state, now);
            return messages.component(left > 0 ? "shapeshifter.cooldown" : "shapeshifter.ready", "seconds", left);
        }
        ShiftAppearance skin = shift.appearance;
        Player target = shift.target.player();
        return messages.component(skin == null ? "shapeshifter.casting" : "shapeshifter.active",
                "player", skin != null ? skin.name() : target != null ? target.getName() : "?",
                "seconds", remaining(shift.deadline, now));
    }

    private void refresh(PlayerGameState owner) {
        var manager = room.taskManager();
        Player player = owner.player();
        if (player == null || manager == null || !manager.isStarted()) return;
        // 计分板会读取破坏状态，放到实体线程的下一次调度，避免与会议开始时反向获取锁。
        scheduler.runAtEntity(player, () -> {
            if (manager.isStarted() && room.state() == GameState.PLAYING && owner.player() == player
                    && room.participant(owner.playerId()) == owner) manager.refreshScoreboard(owner);
        });
    }

    private void recoveryHint(Player player, long millis) {
        UUID id = player.getUniqueId();
        if (hidden(id)) return;
        if (millis == 0) {
            player.sendActionBar(Component.empty());
            return;
        }
        player.sendActionBar(messages.component("shapeshifter.recovery"));
        long until = recovery.getOrDefault(id, 0L);
        scheduler.runAtEntityLater(player, () -> {
            if (room.state() == GameState.PLAYING && recovery.remove(id, until) && !locked(id) && !hidden(id)) {
                player.sendActionBar(Component.empty());
            }
        }, (millis + 49L) / 50L);
    }

    private void stop(Shift shift, long now, boolean feedback) {
        UUID id = shift.owner.playerId();
        if (!shifts.remove(id, shift)) return;
        if (shift.timer != null) shift.timer.cancel();
        if (shift.trace != null) {
            synchronized (shift.trace) { entities.destroy(shift.trace); }
        }
        boolean transformed = shift.appearance != null;
        if (transformed) {
            if (feedback) recovery.put(id, now + shift.delays.revertRecovery());
            cooldowns.put(shift.owner, now + room.activeSettings().shiftTiming().cooldownSeconds() * 1000L);
            shift.appearance.retire();
        }
        Player owner = shift.owner.player();
        if (owner == null || shift.owner.isOffline()) return;
        if (!transformed && !feedback && room.state() == GameState.PLAYING) {
            refresh(shift.owner);
        }
        if (transformed) {
            room.cameraManager().restoreBodyAppearance(owner, shift.owner);
            resync(owner, false, feedback);
        }
        if (feedback) {
            owner.sendMessage(messages.chat(transformed ? "shapeshifter.reverted" : "shapeshifter.cancelled"));
            if (transformed) recoveryHint(owner, shift.delays.revertRecovery());
            else owner.sendActionBar(Component.empty());
            refresh(shift.owner);
        }
    }

    // 只刷新服务端已追踪、原本可见的实体。重新配对仍经过视野过滤器，绝不主动生成远处的玩家。
    private void resync(Player owner, boolean entering, boolean feedback) {
        UUID id = owner.getUniqueId();
        if (feedback) {
            Sound sound = config.shapeshiftSound(entering);
            scheduler.runAtEntity(owner, () -> {
                if (!owner.isOnline() || room.state() != GameState.PLAYING || !room.isInMatch(id)) return;
                if (sound.volume() > 0) owner.playSound(sound, Sound.Emitter.self());
                if (hidden(id)) return;
                Location center = owner.getLocation().add(0, 1, 0);
                particles(owner, center, entering);
                for (Player viewer : List.copyOf(owner.getTrackedBy())) {
                    PlayerGameState state = room.participant(viewer.getUniqueId());
                    if (state == null || viewer == owner) continue;
                    scheduler.runAtEntity(viewer, () -> {
                        if (room.state() != GameState.PLAYING || state.player() != viewer
                                || room.participant(state.playerId()) != state || !viewer.canSee(owner)
                                || viewer.getWorld() != center.getWorld() || hidden(id)) return;
                        double distance = viewer.getLocation().distanceSquared(center);
                        Faction faction = state.role().faction();
                        if (distance > 256 || (!state.isDead() && (!room.visionController().allowsDistance(faction, distance)
                                || (faction == Faction.CREWMATE && room.sabotage().lightsDown() && distance > 16)))) return;
                        particles(viewer, center, entering);
                        if (sound.volume() > 0) viewer.playSound(sound, center.getX(), center.getY(), center.getZ());
                    });
                }
            });
        }
        if (hidden(id)) return;
        scheduler.runAtEntity(owner, () -> {
            if (!owner.isOnline() || hidden(id)) return;
            for (Player viewer : List.copyOf(owner.getTrackedBy())) {
                if (owner == viewer || (entering && !room.isInMatch(viewer.getUniqueId()))) continue;
                scheduler.runAtEntity(viewer, () -> {
                    if (!viewer.isOnline() || !owner.isOnline() || !viewer.canSee(owner) || hidden(id)
                            || viewer.getWorld() != owner.getWorld()) return;
                    viewer.hideEntity(plugin, owner);
                    viewer.showEntity(plugin, owner);
                });
            }
        });
    }

    private static void particles(Player viewer, Location center, boolean entering) {
        viewer.spawnParticle(entering ? Particle.WITCH : Particle.END_ROD, center, 32, 0.37, 0.55, 0.37, 0.045);
    }

    public synchronized void interrupt() {
        generation++;
        recovery.clear();
        for (Shift shift : List.copyOf(shifts.values())) stop(shift, System.currentTimeMillis(), false);
    }

    synchronized void disconnect(PlayerGameState state) {
        UUID id = state.playerId();
        lastUse.remove(id);
        recovery.remove(id);
        for (Shift shift : List.copyOf(shifts.values())) {
            if (shift.owner == state || (shift.target == state && shift.appearance == null)) {
                stop(shift, System.currentTimeMillis(), false);
            } else if (shift.appearance != null) {
                shift.appearance.forget(id);
                if (shift.trace != null) {
                    Player viewer = state.player();
                    if (viewer != null) shift.trace.destroyFor(viewer);
                    else shift.trace.viewers().remove(id);
                }
            }
        }
    }

    synchronized void clear() {
        interrupt();
        cooldowns.clear();
        lastUse.clear();
    }
}
