package top.arcmc.amongus.task;

import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Player;
import top.arcmc.amongus.game.PlayerGameState;
import top.arcmc.amongus.role.Faction;

import java.util.List;
import java.util.Set;

/**
 * 任务可视化特效。
 *
 * 由房间设置「任务可视化」控制；服务器/客户端可关闭粒子以提升性能。
 */
public final class TaskVisuals {

    private static final int RING_POINTS = 8;
    private static final Set<String> PUBLIC_EFFECT_TYPES = Set.of("scan", "shields", "asteroid", "waste", "refuel");

    private TaskVisuals() {
    }

    static boolean hasPublicEffects(String taskType, boolean multipleSteps) {
        return PUBLIC_EFFECT_TYPES.contains(taskType) && (multipleSteps || !"refuel".equals(taskType));
    }

    public static boolean canBroadcast(AssignedTask task, PlayerGameState participant) {
        return task.publicVisual() && participant != null && !participant.isDead() && !participant.isOffline()
                && participant.role().faction() == Faction.CREWMATE;
    }

    /**
     * 在头顶绘制光环，并从光环向下发射扫描粒子。
     * 必须在玩家所属区域线程调用（Folia）。
     */
    public static void aura(Player player, boolean privateEffect) {
        if (player == null || !player.isOnline()) {
            return;
        }
        Location halo = player.getLocation().add(0, player.getEyeHeight() + 0.28D, 0);
        List<Player> viewers = otherViewers(player, halo.getWorld(), privateEffect);
        for (int i = 0; i < RING_POINTS; i++) {
            double angle = Math.PI * 2.0D * i / RING_POINTS;
            Location point = halo.clone().add(Math.cos(angle) * 0.75D, 0, Math.sin(angle) * 0.75D);
            sendParticle(player, viewers, Particle.END_ROD, point, 1, 0, 0, 0, 0);
            // count=0 时，粒子包使用偏移量作为发射方向。
            sendParticle(player, viewers, Particle.END_ROD, point, 0, 0, -1, 0, 0.18D);
        }
    }

    public static void wasteDischarge(TaskContext context) {
        stationBurst(context, Particle.CLOUD, Particle.COMPOSTER, Sound.BLOCK_COMPOSTER_EMPTY);
    }

    public static void engineIgnition(TaskContext context) {
        stationBurst(context, Particle.FLAME, Particle.SMOKE, null);
    }

    private static void stationBurst(TaskContext context, Particle burst, Particle accent, Sound sound) {
        Player player = context.player();
        boolean visualsEnabled = context.room().activeSettings().taskVisual();
        if ((!visualsEnabled && sound == null) || context.task().fake() || !player.isOnline()) {
            return;
        }
        var participant = context.room().participant(player.getUniqueId());
        Location origin = context.task().currentPoint().location().add(0, 0.8D, 0);
        if (participant == null || participant.isOffline() || !player.getWorld().equals(origin.getWorld())) {
            return;
        }
        boolean shared = visualsEnabled && canBroadcast(context.task(), participant);
        if (visualsEnabled) {
            List<Player> viewers = otherViewers(player, origin.getWorld(), !shared);
            sendParticle(player, viewers, burst, origin, 36, 0.65D, 0.3D, 0.65D, 0.18D);
            sendParticle(player, viewers, accent, origin.clone().add(0, 0.35D, 0), 24, 0.75D, 0.55D, 0.75D, 0.10D);
        }
        if (sound != null) {
            if (shared) {
                origin.getWorld().playSound(origin, sound, 0.9F, 0.85F);
            } else {
                player.playSound(origin, sound, 0.9F, 0.85F);
            }
        }
    }

    private static List<Player> otherViewers(Player source, World world, boolean privateEffect) {
        return privateEffect ? List.of() : world.getPlayers().stream()
                .filter(viewer -> !viewer.getUniqueId().equals(source.getUniqueId()))
                .toList();
    }

    private static void sendParticle(Player source, List<Player> viewers, Particle particle, Location location,
                                     int count, double offsetX, double offsetY, double offsetZ, double speed) {
        source.spawnParticle(particle, location, count, offsetX, offsetY, offsetZ, speed, null, true);
        if (!viewers.isEmpty()) {
            location.getWorld().spawnParticle(particle, viewers, source, location.getX(), location.getY(), location.getZ(),
                    count, offsetX, offsetY, offsetZ, speed, null, false);
        }
    }

    /**
     * 任务完成时的一次性特效（例如护盾点亮完成）。
     * 光点从一圈起始位置向外飞散，同时在玩家周围扩散火花。
     */
    public static void completion(Player player, boolean privateEffect) {
        if (player == null || !player.isOnline()) {
            return;
        }
        Location base = player.getLocation();
        List<Player> viewers = otherViewers(player, base.getWorld(), privateEffect);
        int rays = 24;
        for (int i = 0; i < rays; i++) {
            double angle = Math.PI * 2.0D * i / rays;
            double x = Math.cos(angle);
            double z = Math.sin(angle);
            Location origin = base.clone().add(x * 0.9D, 0.85D, z * 0.9D);
            // count=0 时，粒子包的偏移量代表方向，速度乘在方向上。
            sendParticle(player, viewers, Particle.END_ROD, origin, 0, x, 0.22D, z, 0.16D);
        }
        sendParticle(player, viewers, Particle.ELECTRIC_SPARK,
                base.clone().add(0.0D, 1.0D, 0.0D), 48, 0.75D, 0.6D, 0.75D, 0.18D);
    }
}
