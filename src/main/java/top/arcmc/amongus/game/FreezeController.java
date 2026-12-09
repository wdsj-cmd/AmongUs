package top.arcmc.amongus.game;

import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;

import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 开局/会议冻结。
 *
 * 方案：
 * 1. 只把 JUMP_STRENGTH 基础值设为 0；不修改 MOVEMENT_SPEED。
 *    原版客户端会用 MOVEMENT_SPEED 属性计算 FOV，归零会让会议/开局冻结时画面被放大。
 * 2. gravity=false、velocity=0；
 * 3. PlayerMoveEvent 把位置拉回原点（保留视角）；
 * 4. 每 5 tick 在玩家实体调度器上兜底检查漂移。
 *
 * Folia：所有玩家状态修改都在实体调度器；PlayerMoveEvent 本身在区域线程。
 */
public final class FreezeController {

    private final JavaPlugin plugin;
    private final SchedulerAdapter scheduler;
    private final Map<UUID, FrozenState> frozen = new ConcurrentHashMap<>();

    public FreezeController(JavaPlugin plugin, SchedulerAdapter scheduler) {
        this.plugin = plugin;
        this.scheduler = scheduler;
    }

    public boolean isFrozen(UUID playerId) {
        return playerId != null && frozen.containsKey(playerId);
    }

    public boolean isTeleporting(UUID playerId) {
        FrozenState state = frozen.get(playerId);
        return state != null && state.teleporting;
    }

    public void freeze(Player player, Location origin) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!scheduler.isOwnedByCurrentRegion(player)) {
            scheduler.runAtEntity(player, () -> freezeNow(player, origin));
            return;
        }
        freezeNow(player, origin);
    }

    private void freezeNow(Player player, Location origin) {
        if (!player.isOnline()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        FrozenState existing = frozen.get(playerId);
        if (existing != null) {
            existing.origin = origin.clone();
            player.setVelocity(new Vector(0, 0, 0));
            return;
        }

        AttributeSnapshot jump = AttributeSnapshot.capture(player, Attribute.JUMP_STRENGTH);
        AttributeSnapshot.zero(player, Attribute.JUMP_STRENGTH);

        boolean gravity = player.hasGravity();
        player.setGravity(false);
        player.setVelocity(new Vector(0, 0, 0));
        player.setFallDistance(0.0F);
        player.setFireTicks(0);

        FrozenState state = new FrozenState(origin.clone(), jump, gravity);
        frozen.put(playerId, state);

        state.task = scheduler.runAtEntityTimer(player, () -> {
            FrozenState current = frozen.get(playerId);
            if (current == null || !player.isOnline()) {
                return;
            }
            player.setVelocity(new Vector(0, 0, 0));
            player.setFallDistance(0.0F);
            if (current.teleporting) {
                return;
            }
            Location location = player.getLocation();
            if (location.getWorld() == null || current.origin.getWorld() == null) {
                return;
            }
            if (!location.getWorld().equals(current.origin.getWorld())) {
                teleportInternal(player, current, current.origin, null);
                return;
            }
            long now = System.currentTimeMillis();
            if (location.distanceSquared(current.origin) > 0.25D && now - current.lastGuardTeleport > 800L) {
                current.lastGuardTeleport = now;
                teleportInternal(player, current, current.origin, null);
            }
        }, 5L, 5L);
    }

    public void unfreeze(Player player) {
        if (player == null) {
            return;
        }
        if (!scheduler.isOwnedByCurrentRegion(player)) {
            scheduler.runAtEntity(player, () -> unfreezeNow(player));
            return;
        }
        unfreezeNow(player);
    }

    private void unfreezeNow(Player player) {
        FrozenState state = frozen.remove(player.getUniqueId());
        if (state == null) {
            return;
        }
        if (state.task != null) {
            state.task.cancel();
        }
        AttributeSnapshot.restore(player, Attribute.JUMP_STRENGTH, state.jump);
        player.setGravity(state.gravity);
        player.setVelocity(new Vector(0, 0, 0));
        player.setFallDistance(0.0F);
    }

    /**
     * 冻结期间允许插件传送（例如开局/会议传送）。
     */
    public void teleport(Player player, Location destination, Consumer<Boolean> callback) {
        FrozenState state = frozen.get(player.getUniqueId());
        if (state == null) {
            scheduler.teleportAsync(player, destination, callback);
            return;
        }
        state.teleporting = true;
        teleportInternal(player, state, destination, callback);
    }

    private void teleportInternal(Player player, FrozenState state, Location destination, Consumer<Boolean> callback) {
        scheduler.teleportAsync(player, destination, success -> {
            if (Boolean.TRUE.equals(success)) {
                state.origin = destination.clone();
            }
            state.teleporting = false;
            if (callback != null) {
                callback.accept(success);
            }
        });
    }

    /**
     * PlayerMoveEvent 处理：位置拉回原点，但允许转头。
     */
    public void handleMove(PlayerMoveEvent event) {
        FrozenState state = frozen.get(event.getPlayer().getUniqueId());
        if (state == null || state.teleporting || event.getTo() == null) {
            return;
        }
        Location from = event.getFrom();
        Location to = event.getTo();
        if (from.getX() == to.getX() && from.getY() == to.getY() && from.getZ() == to.getZ()) {
            return;
        }
        event.setTo(new Location(from.getWorld(), from.getX(), from.getY(), from.getZ(), to.getYaw(), to.getPitch()));
    }

    public void clearAll() {
        for (UUID playerId : new ArrayList<>(frozen.keySet())) {
            Player player = plugin.getServer().getPlayer(playerId);
            if (player != null) {
                scheduler.runAtEntity(player, () -> unfreezeNow(player));
            }
        }
        frozen.clear();
    }

    private static final class FrozenState {
        private volatile Location origin;
        private final AttributeSnapshot jump;
        private final boolean gravity;
        private volatile TaskHandle task;
        private volatile boolean teleporting;
        private volatile long lastGuardTeleport;

        private FrozenState(Location origin, AttributeSnapshot jump, boolean gravity) {
            this.origin = origin;
            this.jump = jump;
            this.gravity = gravity;
        }
    }

    private record AttributeSnapshot(double base, java.util.List<AttributeModifier> modifiers) {

        static AttributeSnapshot capture(Player player, Attribute attribute) {
            AttributeInstance instance = player.getAttribute(attribute);
            if (instance == null) {
                return null;
            }
            return new AttributeSnapshot(instance.getBaseValue(), new ArrayList<>(instance.getModifiers()));
        }

        static void zero(Player player, Attribute attribute) {
            AttributeInstance instance = player.getAttribute(attribute);
            if (instance == null) {
                return;
            }
            for (AttributeModifier modifier : new ArrayList<>(instance.getModifiers())) {
                instance.removeModifier(modifier);
            }
            instance.setBaseValue(0.0D);
        }

        static void restore(Player player, Attribute attribute, AttributeSnapshot snapshot) {
            AttributeInstance instance = player.getAttribute(attribute);
            if (instance == null) {
                return;
            }
            for (AttributeModifier modifier : new ArrayList<>(instance.getModifiers())) {
                instance.removeModifier(modifier);
            }
            if (snapshot == null) {
                return;
            }
            instance.setBaseValue(snapshot.base);
            for (AttributeModifier modifier : snapshot.modifiers) {
                instance.addModifier(modifier);
            }
        }
    }
}
