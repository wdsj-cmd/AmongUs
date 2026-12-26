package top.arcmc.amongus.config;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import top.arcmc.amongus.storage.Database.MySqlSettings;

import java.util.List;
import java.util.Locale;

/**
 * config.yml 的类型化读取层。
 *
 * 这里只做读取和兜底，不缓存会变化的值（reload 后重新读取）。
 */
public final class PluginConfig {

    private static final String BOOK_OPEN_SOUND = "minecraft:item.book.page_turn";

    private final JavaPlugin plugin;
    private volatile FileConfiguration config;

    public PluginConfig(JavaPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        plugin.reloadConfig();
        this.config = plugin.getConfig();
    }

    public FileConfiguration raw() {
        return config;
    }

    public String prefix() {
        return config.getString("prefix", "<dark_gray>[<red>AU<dark_gray>] <gray>");
    }

    public List<String> matchBlockedCommands() {
        FileConfiguration current = config;
        String path = "match.blocked-commands";
        return current.contains(path, true) ? current.getStringList(path) : List.of();
    }

    public int minPlayers() {
        return Math.max(2, config.getInt("min-players", 3));
    }

    public int startCountdownSeconds() {
        return Math.max(1, config.getInt("start-countdown-seconds", 10));
    }

    public int waitingCountdownSeconds() {
        return Math.max(0, config.getInt("waiting-countdown-seconds", 600));
    }

    public boolean waitingAutoStart() {
        return config.getBoolean("waiting-auto-start", true);
    }

    /**
     * 对局中玩家退出后等待重连的宽限秒数；0 表示立即判定。
     */
    public int disconnectGraceSeconds() {
        return Math.max(0, config.getInt("disconnect-grace-seconds", 30));
    }

    public Sound gameEntrySound() {
        return configuredSound("game-entry-sound", "minecraft:block.note_block.chime");
    }

    public Sound ventEntrySound() {
        return configuredSound("vent-entry-sound", "minecraft:block.iron_trapdoor.open");
    }

    public Sound ventExitSound() {
        return configuredSound("vent-exit-sound", "minecraft:block.iron_trapdoor.close");
    }

    public Sound taskMenuOpenSound() {
        return configuredSound("task-menu-open-sound", BOOK_OPEN_SOUND);
    }

    public Sound taskMenuOpenSound(String taskId) {
        Sound fallback = taskMenuOpenSound();
        if (taskId == null || taskId.isBlank()) {
            return fallback;
        }
        String path = "task-menu-open-sounds." + taskId.toLowerCase(Locale.ROOT);
        return configuredSound(path, fallback.name().asString(), fallback.volume());
    }

    public Sound sabotageMenuOpenSound() {
        return configuredSound("sabotage-menu-open-sound", BOOK_OPEN_SOUND);
    }

    public Sound mapOpenSound() {
        return configuredSound("map-open-sound", BOOK_OPEN_SOUND);
    }

    public Sound guardianShieldBreakSound() {
        return configuredSound("guardian-shield-break-sound", "minecraft:item.shield.break");
    }

    public record ShiftDelays(long transformRecovery, long revertWindup, long revertRecovery) {}

    public ShiftDelays shiftDelays() {
        return new ShiftDelays(shiftMillis("transform-recovery"), shiftMillis("revert-windup"), shiftMillis("revert-recovery"));
    }

    private long shiftMillis(String key) {
        double seconds = config.getDouble("shapeshifter-timing." + key + "-seconds", 0.5);
        return Double.isFinite(seconds) ? Math.round(Math.clamp(seconds, 0.0, 30.0) * 1000) : 500L;
    }

    public Sound shapeshiftSound(boolean entering) {
        return entering ? configuredSound("shapeshifter-sounds.transform", "minecraft:entity.evoker.prepare_summon")
                : configuredSound("shapeshifter-sounds.revert", "minecraft:entity.illusioner.mirror_move");
    }

    public Sound meetingStartSound() {
        return configuredSound("meeting-start-sound", "minecraft:block.anvil.use");
    }

    public Sound matchResultSound(boolean won) {
        return won ? configuredSound("game-end-sounds.win", "minecraft:entity.player.levelup")
                : configuredSound("game-end-sounds.lose", "minecraft:entity.villager.no");
    }

    private Sound configuredSound(String path, String defaultId) {
        return configuredSound(path, defaultId, 1.0F);
    }

    private Sound configuredSound(String path, String defaultId, float defaultVolume) {
        String configuredId = config.getString(path + ".id");
        NamespacedKey id = configuredId == null ? null : NamespacedKey.fromString(configuredId.trim());
        Object configuredVolume = config.get(path + ".volume");
        double volume = configuredVolume instanceof Number value ? value.doubleValue() : defaultVolume;
        if (!Double.isFinite(volume) || volume < 0 || volume > Float.MAX_VALUE) {
            volume = defaultVolume;
        }
        return Sound.sound(Key.key(id == null ? defaultId : id.toString()), Sound.Source.MASTER, (float) volume, 1.0F);
    }

    public int matchRecordRetentionDays() {
        return Math.max(1, config.getInt("match-record-retention-days", 30));
    }

    /**
     * 对局内存活玩家的可见距离（格）；0 表示不限制。
     */
    public int visionDistance() {
        return Math.max(0, Math.min(128, config.getInt("vision-distance", 16)));
    }

    /**
     * Xaero 小地图服务端限制：OFF / FAIR_PLAY / FULL_DISABLE。
     */
    public String xaeroMode() {
        String raw = config.getString("xaero-mode", "FAIR_PLAY");
        if (raw == null || raw.isBlank()) {
            return "OFF";
        }
        return raw.trim().toUpperCase(java.util.Locale.ROOT).replace('-', '_');
    }

    public int reconnectGraceSeconds() {
        return Math.max(5, config.getInt("reconnect-grace-seconds", 60));
    }

    public int hostVoteDurationSeconds() {
        return Math.max(5, config.getInt("host-vote-duration-seconds", 30));
    }

    public int ghostIntervalTicks() {
        return Math.max(1, config.getInt("ghost-guard.interval-ticks", 10));
    }

    public boolean ghostProtectDead() {
        return config.getBoolean("ghost-guard.dead", true);
    }

    public boolean ghostProtectAlive() {
        return config.getBoolean("ghost-guard.alive", true);
    }

    public boolean worldBorderEnabled() {
        return config.getBoolean("world-border.enabled", true);
    }

    public int worldBorderWarningDistance() {
        return Math.max(0, (int) Math.round(config.getDouble("world-border.warning-distance", 3.0D)));
    }

    public boolean worldBorderShowDead() {
        return config.getBoolean("world-border.show-dead", true);
    }

    public String highlightMode() {
        String mode = config.getString("highlight.mode", "GLOW");
        mode = mode == null ? "GLOW" : mode.trim().toUpperCase(Locale.ROOT);
        return switch (mode) {
            case "GLOW", "PARTICLE", "BOTH", "NONE" -> mode;
            default -> "GLOW";
        };
    }

    public double highlightDistance() {
        return Math.max(0.0D, config.getDouble("highlight.distance", 8.0D));
    }

    public boolean highlightParticleBeam() {
        return config.getBoolean("highlight.particle-beam", false);
    }

    public boolean scoreboardEnabled() {
        return config.getBoolean("scoreboard.enabled", true);
    }

    public boolean actionbarGuideEnabled() {
        return config.getBoolean("actionbar-guide.enabled", true);
    }

    public String deadTaskMode() {
        String mode = config.getString("dead-task.mode", "AUTO");
        mode = mode == null ? "AUTO" : mode.trim().toUpperCase(Locale.ROOT);
        return switch (mode) {
            case "AUTO", "GUI", "STAND" -> mode;
            default -> "AUTO";
        };
    }

    public int deadTaskStandSeconds() {
        return Math.max(1, config.getInt("dead-task.stand-seconds", 10));
    }

    public int dataTransferSeconds() {
        return Math.max(1, config.getInt("tasks.data-transfer-seconds", 5));
    }

    // ---------------- 聊天 ----------------

    public String chatMode() {
        String mode = config.getString("chat.mode", "AUTO");
        mode = mode == null ? "AUTO" : mode.trim().toUpperCase(Locale.ROOT);
        return switch (mode) {
            case "AUTO", "TRCHAT", "PLAIN" -> mode;
            default -> "AUTO";
        };
    }

    public String gameChannel() {
        return config.getString("chat.game-channel", "AmongUsGame");
    }

    public String deadChannel() {
        return config.getString("chat.dead-channel", "AmongUsDead");
    }

    public String gamePermission() {
        return config.getString("chat.game-permission", "amongus.channel.game");
    }

    public String deadPermission() {
        return config.getString("chat.dead-permission", "amongus.channel.dead");
    }

    public boolean aliveScopeOnly() {
        return config.getBoolean("chat.alive-scope-only", true);
    }

    public boolean aliveOnlyInMeeting() {
        return config.getBoolean("chat.alive-only-in-meeting", false);
    }

    public boolean deadCanSeeAliveChat() {
        return config.getBoolean("chat.dead-can-see-alive-chat", true);
    }

    public List<String> blockedChannelCommands() {
        return config.getStringList("chat.block-channel-commands");
    }

    public List<String> deadBlockedCommands() {
        return config.getStringList("chat.dead-blocked-commands");
    }

    public boolean allowDeadToDeadPrivate() {
        return config.getBoolean("chat.allow-dead-to-dead-private", true);
    }

    public boolean misidechatGuard() {
        return config.getBoolean("chat.misidechat-guard", true);
    }

    // ---------------- 数据库 ----------------

    public String databaseType() {
        return config.getString("database.type", "sqlite");
    }

    public String databaseFile() {
        return config.getString("database.file", "amongus.db");
    }

    public MySqlSettings mysqlSettings() {
        return new MySqlSettings(config.getString("database.mysql.host", "127.0.0.1"),
                config.getInt("database.mysql.port", 3306),
                config.getString("database.mysql.database", "amongus"),
                config.getString("database.mysql.username", "amongus"),
                config.getString("database.mysql.password", ""),
                config.getString("database.mysql.ssl-mode", "REQUIRED"));
    }

    // ---------------- 房间默认设置 ----------------

    public RoomSettings defaultRoomSettings() {
        ConfigurationSection section = config.getConfigurationSection("defaults.room");
        return RoomSettings.fromConfig(section);
    }
}
