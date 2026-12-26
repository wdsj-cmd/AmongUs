package top.arcmc.amongus.game;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import top.arcmc.amongus.Amongus;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.hook.ChatService;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.config.RoomSettings;
import top.arcmc.amongus.map.AmongusMap;
import top.arcmc.amongus.map.SpawnPoint;
import top.arcmc.amongus.packet.CorpseManager;
import top.arcmc.amongus.packet.PacketBossBar;
import top.arcmc.amongus.packet.PacketEffects;
import top.arcmc.amongus.packet.PlayerVisibility;
import top.arcmc.amongus.packet.PlayerWorldBorder;
import top.arcmc.amongus.role.Faction;
import top.arcmc.amongus.role.GuardianAngelRole;
import top.arcmc.amongus.role.ShapeshifterRole;
import top.arcmc.amongus.role.Role;
import top.arcmc.amongus.role.RoleContext;
import top.arcmc.amongus.role.RoleRegistry;
import top.arcmc.amongus.sabotage.SabotageManager;
import top.arcmc.amongus.camera.CameraManager;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;
import top.arcmc.amongus.storage.MatchRepository;
import top.arcmc.amongus.packet.VirtualEntityManager;
import top.arcmc.amongus.task.TaskClickRegistry;
import top.arcmc.amongus.task.TaskManager;
import top.arcmc.amongus.task.TaskRegistry;
import top.arcmc.amongus.util.Keys;
import top.arcmc.amongus.vent.VentClickRegistry;
import top.arcmc.amongus.vent.VentManager;
import top.arcmc.amongus.util.Text;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * 一张地图对应的房间。
 *
 * 状态机：WAITING -> STARTING(过场) -> PLAYING -> MEETING -> ENDING -> WAITING
 * 阶段 2 实现 WAITING/STARTING/PLAYING 与清理；MEETING 在阶段 4 填充。
 */
public final class GameRoom {

    public static final int EMPTY_HAND_SLOT = 3;
    private static final int IMPOSTOR_KILL_SLOT = 0;
    private static final int IMPOSTOR_MEETING_BUTTON_SLOT = 1;
    private static final int CREWMATE_MEETING_BUTTON_SLOT = 7;
    private static final Particle.DustOptions KILL_DUST = new Particle.DustOptions(Color.fromRGB(0xB62D3C), 1.05F);
    private static final Particle.DustOptions SHIELD_DUST = new Particle.DustOptions(Color.fromRGB(0x64E7FF), 1.25F);
    private static final Particle.DustOptions KILL_SLASH = new Particle.DustOptions(Color.fromRGB(0xF53446), 1.45F);
    private static final double WITNESS_VIEW_COSINE = Math.cos(Math.toRadians(55));
    // Blindness cuts off distant entities even if the map's normal view distance is larger.
    private static final double WITNESS_LIGHTS_OUT_DISTANCE_SQUARED = 4.0D * 4.0D;

    public enum QueueResult {
        SUCCESS,
        MAP_BUSY,
        FULL,
        ALREADY_QUEUED,
        ALREADY_IN_MATCH
    }

    private final JavaPlugin plugin;
    private final AmongusMap map;
    private final Messages messages;
    private final PluginConfig config;
    private final SchedulerAdapter scheduler;
    private final RoomSettings defaultSettings;
    private final FreezeController freeze;
    private final RoleRegistry roles;
    private final CorpseManager corpses;
    private final PlayerVisibility visibility;
    private final GhostGuard ghostGuard;
    private final MeetingManager meetingManager;
    private final GuardianAngels guardians;
    private final Shapeshifters shapeshifters;
    private final TaskManager taskManager;
    private final VentManager ventManager;
    private final CameraManager cameraManager;
    private final SabotageManager sabotage;
    private final NametagHider nametagHider;
    private final MatchNameplates nameplates;
    private final MatchTabColors tabColors;
    private final VisionController vision;
    private final KillPreview killPreview;
    private final ChatService chat;
    private volatile Boolean previousLocatorBar;

    // Folia：这些结构只存 UUID / 值对象，不存 Bukkit 对象，可以在任意线程安全读写。
    private final Set<UUID> queue = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Map<UUID, PlayerGameState> participants = new ConcurrentHashMap<>();
    private final AtomicReference<UUID> host = new AtomicReference<>();
    private final AtomicReference<GameState> state = new AtomicReference<>(GameState.WAITING);
    private final AtomicReference<RoomSettings> settings;
    private final AtomicBoolean debugSolo = new AtomicBoolean(false);

    private static final long LAST_KILL_SOUND_TICKS = 20L;
    private static final long LAST_KILL_FEEDBACK_TIMEOUT_TICKS = 40L;
    // 由 sabotage 锁保护；旧结算计时器只能清理自己认领的对局。
    private PendingKillEnd pendingKillEnd;

    private static final class PendingKillEnd {
        private boolean feedbackStarted;
    }

    private volatile RoomSettings activeSettings;
    private volatile TaskHandle startTask;
    private volatile int startRemaining;
    private volatile long startedAt;
    private volatile long meetingReadyAt;

    // 等待阶段 BossBar：倒计时归零前显示剩余时间与当前人数。
    private final PacketBossBar waitingBossBar = new PacketBossBar(BossBar.Color.YELLOW);
    private volatile long waitingCountdownEndsAt;
    private volatile int waitingCountdownTotal;
    // 对局无人检测：连续 5 秒没有任何在线参与者则自动释放地图。
    private volatile long noPlayersSince;

    // 对局数据持久化。
    private final Map<UUID, String> matchParticipantNames = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerGameState> removedParticipants = new ConcurrentHashMap<>();
    private volatile CompletableFuture<Long> matchRecordFuture;
    private volatile String matchWinner;
    private volatile String matchEndReason;

    private final AtomicReference<HostVote> hostVote = new AtomicReference<>();
    private volatile TaskHandle hostVoteTask;
    private volatile Consumer<GameRoom> hostChangeListener;

    // 对局中退出宽限：玩家掉线后等待重连，超时再检测剩余人数。
    private final Map<UUID, QuitGrace> quitGraceTasks = new ConcurrentHashMap<>();

    // 玩家识别颜色（同皮肤玩家也能区分）。
    private static final int[] MARKER_COLORS = {
            0xC51111, 0x132ED1, 0x117F2D, 0xED54BA, 0xEF7D0D,
            0xF5F557, 0x3F474E, 0xD6E0F0, 0x6B2FBB, 0x71491E,
            0x38FEDC, 0x50EF39, 0x6E1717, 0xEDB8B8, 0xB8B8B8,
            0x9F7B5E, 0xEC7578, 0xF5F5A0, 0x8A8A8A, 0x5E5E5E
    };

    public GameRoom(JavaPlugin plugin,
                    AmongusMap map,
                    Messages messages,
                    PluginConfig config,
                    SchedulerAdapter scheduler,
                    RoomSettings defaultSettings,
                    FreezeController freeze,
                    RoleRegistry roles,
                    CorpseManager corpses,
                    PlayerVisibility visibility,
                    TaskRegistry taskRegistry,
                    TaskClickRegistry taskClickRegistry,
                    VirtualEntityManager entities,
                    VentClickRegistry ventClicks) {
        this.plugin = plugin;
        this.map = map;
        this.messages = messages;
        this.config = config;
        this.scheduler = scheduler;
        this.defaultSettings = defaultSettings;
        this.freeze = freeze;
        this.roles = roles;
        this.guardians = new GuardianAngels(this, messages, scheduler);
        this.shapeshifters = new Shapeshifters(this, plugin, messages, config, scheduler, entities);
        this.corpses = corpses;
        this.visibility = visibility;
        this.ghostGuard = new GhostGuard(plugin, scheduler, config, map);
        this.meetingManager = new MeetingManager(this, plugin, messages, scheduler, config,
                corpses, freeze, visibility);
        Amongus amongus = plugin instanceof Amongus owner ? owner : null;
        this.taskManager = amongus == null ? null : new TaskManager(this, amongus, messages, scheduler,
                config, map, taskRegistry, taskClickRegistry, entities);
        this.ventManager = new VentManager(this, plugin, map, messages, config, scheduler, entities,
                visibility, freeze, ventClicks);
        this.sabotage = new SabotageManager(this, messages, scheduler, entities, plugin, config);
        this.cameraManager = new CameraManager(this, plugin, messages, scheduler, freeze, visibility, entities, config);
        this.nametagHider = amongus == null ? null : amongus.nametagHider();
        this.nameplates = new MatchNameplates(this, scheduler, entities);
        this.tabColors = new MatchTabColors(this, scheduler);
        this.vision = new VisionController(this, scheduler, visibility,
                map.visionDistanceOr(config.visionDistance()));
        this.killPreview = new KillPreview(this, scheduler);
        this.chat = amongus == null ? null : amongus.chatService();
        this.settings = new AtomicReference<>(defaultSettings);
    }

    public AmongusMap map() {
        return map;
    }

    public GameState state() {
        return state.get();
    }

    public boolean isLocked() {
        return state.get().isLocked();
    }

    public UUID hostId() {
        return host.get();
    }

    public boolean isHost(UUID playerId) {
        return playerId != null && playerId.equals(host.get());
    }

    public RoomSettings settings() {
        return settings.get();
    }

    public RoomSettings activeSettings() {
        return activeSettings == null ? settings.get() : activeSettings;
    }

    public void setSettings(RoomSettings value) {
        settings.set(value == null ? defaultSettings : value);
    }

    public void setHostChangeListener(Consumer<GameRoom> listener) {
        this.hostChangeListener = listener;
    }

    public List<UUID> queuedPlayers() {
        synchronized (queue) {
            return new ArrayList<>(queue);
        }
    }

    /**
     * 地图配置热重载后恢复等待阶段的排队玩家。
     *
     * 不发送“加入排队”通知，避免重载时刷屏；保留原房主（若仍在队列中）。
     *
     * @param players       原排队玩家
     * @param preferredHost 原房主，可为 null
     * @return 实际恢复的人数
     */
    public int restoreQueue(Collection<UUID> players, UUID preferredHost) {
        if (players == null || players.isEmpty() || state.get() != GameState.WAITING) {
            return 0;
        }
        int added = 0;
        synchronized (queue) {
            for (UUID playerId : players) {
                if (playerId == null || queue.size() >= map.maxPlayers()) {
                    continue;
                }
                if (queue.add(playerId)) {
                    added++;
                }
            }
            if (added > 0 && host.get() == null) {
                UUID candidate = preferredHost != null && queue.contains(preferredHost)
                        ? preferredHost : null;
                if (candidate == null) {
                    for (UUID playerId : queue) {
                        Player player = Bukkit.getPlayer(playerId);
                        if (player != null && player.isOnline()) {
                            candidate = playerId;
                            break;
                        }
                    }
                }
                host.set(candidate);
            }
        }
        return added;
    }

    /**
     * 当前排队中的在线玩家名字，按排队顺序返回。
     */
    public List<String> queuedPlayerNames() {
        List<String> names = new ArrayList<>();
        for (UUID id : queuedPlayers()) {
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.isOnline()) {
                names.add(player.getName());
            }
        }
        return names;
    }

    /**
     * 当前房间玩家名字：等待阶段是排队玩家，开局后是对局参与者。
     * 用于选图菜单悬停显示。
     */
    public List<String> roomPlayerNames() {
        if (state.get().isRunning()) {
            List<String> names = new ArrayList<>();
            for (PlayerGameState gameState : participants.values()) {
                Player player = gameState.player();
                if (player != null && player.isOnline()) {
                    names.add(player.getName());
                }
            }
            return names;
        }
        return queuedPlayerNames();
    }

    public int queuedCount() {
        return queue.size();
    }

    public int onlineQueuedCount() {
        int count = 0;
        for (UUID id : queuedPlayers()) {
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.isOnline()) {
                count++;
            }
        }
        return count;
    }

    public int displayPlayerCount() {
        return state.get().isRunning() ? onlineParticipantCount() : onlineQueuedCount();
    }

    /**
     * 对局中仍在线的参与者数量（用于菜单显示和无人对局检测）。
     */
    public int onlineParticipantCount() {
        int count = 0;
        for (PlayerGameState gameState : participants.values()) {
            Player player = gameState.player();
            if (player != null && player.isOnline()) {
                count++;
            }
        }
        return count;
    }

    public boolean hasOnlineParticipants() {
        return onlineParticipantCount() > 0;
    }

    public boolean isQueued(UUID playerId) {
        return queue.contains(playerId);
    }

    public boolean isInMatch(UUID playerId) {
        return playerId != null && participants.containsKey(playerId);
    }

    public PlayerGameState participant(UUID playerId) {
        return playerId == null ? null : participants.get(playerId);
    }

    public MeetingManager meetingManager() {
        return meetingManager;
    }

    public GuardianAngels guardians() {
        return guardians;
    }

    public Shapeshifters shapeshifters() {
        return shapeshifters;
    }

    public VentManager ventManager() {
        return ventManager;
    }

    public CameraManager cameraManager() {
        return cameraManager;
    }

    public VisionController visionController() {
        return vision;
    }

    public void refreshNametags() {
        if (nametagHider != null) {
            nametagHider.refresh();
        }
    }

    /**
     * 死者临时切换到冒险做任务前，重新对所有在线玩家隐藏。
     *
     * 死亡时的 hidePlayer 状态在切换游戏模式后仍然有效，但代理切服/新连接可能没有收到隐藏；
     * 这里再补一次，保证临时冒险期间仍然不可见。
     */
    public void rehideDeadFromOnline(Player dead) {
        if (dead == null) {
            return;
        }
        List<Player> viewers = new ArrayList<>(Bukkit.getOnlinePlayers());
        viewers.remove(dead);
        if (!viewers.isEmpty()) {
            visibility.hideFrom(dead, viewers);
        }
    }

    public TaskManager taskManager() {
        return taskManager;
    }

    public ChatService chatService() {
        return chat;
    }

    public SabotageManager sabotage() {
        return sabotage;
    }

    /** Use this entry point before activating either a passive or a player-triggered role ability. */
    public Optional<Role> roleWithActiveAbilities(PlayerGameState participant) {
        Role role = participant.role();
        return role.faction() == Faction.CREWMATE && sabotage.communicationsDown()
                ? Optional.empty() : Optional.of(role);
    }

    public KillPreview killPreview() {
        return killPreview;
    }

    public enum MeetingStartResult {
        STARTED, NOT_NOW, SABOTAGE, DISABLED, LIMIT_REACHED
    }

    public MeetingStartResult beginMeeting(boolean emergency, UUID callerId) {
        synchronized (sabotage) {
            if (state.get() != GameState.PLAYING) {
                return MeetingStartResult.NOT_NOW;
            }
            PlayerGameState caller = null;
            if (emergency) {
                if (sabotage.blocksEmergencyMeeting()) {
                    return MeetingStartResult.SABOTAGE;
                }
                caller = callerId == null ? null : participants.get(callerId);
                if (caller == null || caller.isDead() || caller.isOffline()) {
                    return MeetingStartResult.NOT_NOW;
                }
                if (activeSettings().emergencyMeetingLimit() == 0) {
                    return MeetingStartResult.DISABLED;
                }
                if (remainingEmergencyMeetings(caller) == 0) {
                    return MeetingStartResult.LIMIT_REACHED;
                }
            } else if (sabotage.expiredWinMessage() != null) {
                return MeetingStartResult.NOT_NOW;
            }
            if (!state.compareAndSet(GameState.PLAYING, GameState.MEETING)) {
                return MeetingStartResult.NOT_NOW;
            }
            if (caller != null) {
                caller.recordEmergencyMeeting();
            }
            killPreview.clearOutlines();
            guardians.interrupt();
            shapeshifters.interrupt();
            sabotage.onMeetingStart(!emergency);
            return MeetingStartResult.STARTED;
        }
    }

    private int remainingEmergencyMeetings(PlayerGameState caller) {
        return Math.max(0, activeSettings().emergencyMeetingLimit() - caller.emergencyMeetingsUsed());
    }

    public boolean returnToPlaying() {
        synchronized (sabotage) {
            if (!state.compareAndSet(GameState.MEETING, GameState.PLAYING)) {
                return false;
            }
            sabotage.onMeetingEnd();
            return true;
        }
    }

    public boolean inMeetingRegion(Location location) {
        return location != null && map.meetingTriggerRegion().contains(location);
    }

    public Collection<PlayerGameState> participantStates() {
        return List.copyOf(participants.values());
    }

    public int participantCount() {
        return participants.size();
    }

    public long aliveImpostorCount() {
        return participants.values().stream()
                .filter(state -> !state.isDead() && state.role().faction() == Faction.IMPOSTOR)
                .count();
    }

    public long aliveCrewCount() {
        return participants.values().stream()
                .filter(state -> !state.isDead() && state.role().faction() == Faction.CREWMATE)
                .count();
    }

    public long aliveCount() {
        return participants.values().stream().filter(state -> !state.isDead()).count();
    }

    public long startedAt() {
        return startedAt;
    }

    public boolean isKillReady(UUID playerId, long now) {
        PlayerGameState participant = participants.get(playerId);
        return participant != null && now >= participant.killReadyAt();
    }

    public boolean isMeetingReady(long now) {
        return now >= meetingReadyAt;
    }

    /** Round/meeting reset for everyone; a successful kill consumes only the killer's personal timer. */
    public void resetKillCooldown() {
        long readyAt = System.currentTimeMillis() + activeSettings().killCooldown() * 1000L;
        participants.values().forEach(participant -> participant.resetKillCooldown(readyAt));
        killPreview.clearOutlines();
    }

    public void resetMeetingCooldown() {
        meetingReadyAt = System.currentTimeMillis() + activeSettings().meetingStartupCooldown() * 1000L;
    }

    public QueueResult enqueue(Player player) {
        if (state.get().isLocked()) {
            return QueueResult.MAP_BUSY;
        }
        UUID playerId = player.getUniqueId();
        synchronized (queue) {
            if (queue.contains(playerId)) {
                return QueueResult.ALREADY_QUEUED;
            }
            if (queue.size() >= map.maxPlayers()) {
                return QueueResult.FULL;
            }
            queue.add(playerId);
        }

        boolean first = host.compareAndSet(null, playerId);
        int count = onlineQueuedCount();

        // 加入者本人收到确认；已在排队的其他玩家收到“谁加入了哪张图、当前多少人”。
        send(player, messages.chat("queue.joined-self",
                "map", plainMapName(),
                "count", String.valueOf(count)));
        broadcastQueueExcept(playerId, messages.chat("queue.joined",
                "player", player.getName(),
                "map", plainMapName(),
                "count", String.valueOf(count)));
        if (first) {
            send(player, messages.chat("host.assigned", "player", player.getName()));
        }
        tickWaitingBossBar();
        return QueueResult.SUCCESS;
    }

    /**
     * 排队时在聊天栏展示当前房间设置。
     */
    void sendSettingsSummary(Player player) {
        if (state.get() != GameState.WAITING || !isQueued(player.getUniqueId())) {
            return;
        }
        RoomSettings s = settings.get();
        send(player, messages.chat("queue.settings-header"));
        send(player, messages.chat("queue.settings-speed",
                "speed", String.format(Locale.ROOT, "%.2f", s.moveSpeed()),
                "range", String.format(Locale.ROOT, "%.1f", s.killRange()),
                "cooldown", String.valueOf(s.killCooldown())));
        send(player, messages.chat("queue.settings-meeting",
                "meeting", String.valueOf(s.meetingDuration()),
                "startup", String.valueOf(s.meetingStartupCooldown()),
                "impostors", String.valueOf(s.impostorMax())));
        send(player, messages.chat("queue.settings-emergency-limit", "count", s.emergencyMeetingLimit()));
        send(player, messages.chat("queue.settings-vote-targets", "status", messages.text(s.publicVoteTargets()
                ? "settings.lore.public-vote-targets-on" : "settings.lore.public-vote-targets-off")));
        send(player, messages.chat("queue.settings-tasks",
                "common", String.valueOf(s.taskCommon()),
                "short", String.valueOf(s.taskShort()),
                "long", String.valueOf(s.taskLong())));
        String progress = switch (s.progressMode()) {
            case ALWAYS -> messages.text("settings.progress.always");
            case MEETING -> messages.text("settings.progress.meeting");
            case NEVER -> messages.text("settings.progress.never");
        };
        send(player, messages.chat("queue.settings-extra",
                "progress", progress,
                "dead", messages.text(s.deadTasks()
                        ? "settings.lore.dead-tasks-on" : "settings.lore.dead-tasks-off"),
                "visual", messages.text(s.taskVisual()
                        ? "settings.lore.task-visual-on" : "settings.lore.task-visual-off")));
    }

    public boolean dequeue(Player player) {
        UUID playerId = player.getUniqueId();
        if (!queue.remove(playerId)) {
            return false;
        }
        cancelVoteIfBroken(playerId);
        if (isHost(playerId)) {
            reassignHost(playerId);
        }
        resetIfEmpty();
        waitingBossBar.hide(player);
        send(player, messages.chat("queue.left"));
        tickWaitingBossBar();
        return true;
    }

    public boolean dequeueQuietly(UUID playerId) {
        if (!queue.remove(playerId)) {
            return false;
        }
        cancelVoteIfBroken(playerId);
        if (isHost(playerId)) {
            reassignHost(playerId);
        }
        resetIfEmpty();
        Player player = Bukkit.getPlayer(playerId);
        if (player != null && player.isOnline()) {
            waitingBossBar.hide(player);
        } else {
            waitingBossBar.forget(playerId);
        }
        tickWaitingBossBar();
        return true;
    }

    private void cancelVoteIfBroken(UUID leaving) {
        HostVote vote = hostVote.get();
        if (vote == null) {
            return;
        }
        if (leaving.equals(vote.target) || leaving.equals(vote.originalHost)) {
            cancelHostVote();
        }
    }

    private void reassignHost(UUID leaving) {
        UUID current = host.get();
        if (current != null && !current.equals(leaving)) {
            return;
        }
        UUID next = null;
        synchronized (queue) {
            for (UUID id : queue) {
                Player player = Bukkit.getPlayer(id);
                if (player != null && player.isOnline()) {
                    next = id;
                    break;
                }
            }
            if (next == null && !queue.isEmpty()) {
                next = queue.iterator().next();
            }
        }
        host.set(next);
        if (next != null) {
            Player player = Bukkit.getPlayer(next);
            String name = player == null ? "?" : player.getName();
            // 具体偏好由 GameManager.applyHostPreferences 在房主变更后应用。
            broadcast(messages.chat("host.changed", "player", name));
            Consumer<GameRoom> listener = hostChangeListener;
            if (listener != null) {
                listener.accept(this);
            }
        }
    }

    private void resetIfEmpty() {
        if (queue.isEmpty()) {
            host.set(null);
            settings.set(defaultSettings);
            cancelHostVote();
            waitingCountdownEndsAt = 0;
            waitingBossBar.hideAll();
        }
    }

    /**
     * 等待阶段 BossBar：显示地图、当前人数与倒计时，不显示玩家名字。
     *
     * 由 GameManager 的全局 1 秒任务驱动；人数达到 requiredMin 后开始倒计时，
     * 归零时按配置自动开局。若人数不足则显示等待玩家状态。
     */
    public void tickWaitingBossBar() {
        if (state.get() != GameState.WAITING) {
            hideWaitingBossBar();
            return;
        }
        List<UUID> queued = queuedPlayers();
        int count = onlineQueuedCount();
        if (count <= 0) {
            hideWaitingBossBar();
            return;
        }

        int minimum = requiredMin();
        if (count < minimum) {
            waitingCountdownEndsAt = 0;
            float progress = Math.min(1.0F, count / (float) minimum);
            showQueuedBossBar(queued, messages.component("queue.bossbar-waiting",
                    "map", plainMapName(),
                    "count", String.valueOf(count),
                    "min", String.valueOf(minimum)), progress);
            return;
        }

        long now = System.currentTimeMillis();
        if (waitingCountdownEndsAt == 0) {
            waitingCountdownTotal = config.waitingCountdownSeconds();
            waitingCountdownEndsAt = waitingCountdownTotal <= 0
                    ? -1L
                    : now + waitingCountdownTotal * 1000L;
        }
        if (waitingCountdownEndsAt < 0) {
            showReadyBossBar(queued, count);
            return;
        }

        long remainingMillis = waitingCountdownEndsAt - now;
        if (remainingMillis <= 0) {
            if (config.waitingAutoStart() && startMatch(false)) {
                hideWaitingBossBar();
                return;
            }
            if (state.get() != GameState.WAITING) {
                hideWaitingBossBar();
                return;
            }
            // 自动开局失败（例如任务点不足）或关闭了自动开局，等房主手动开始。
            waitingCountdownEndsAt = -1L;
            showReadyBossBar(queued, count);
            return;
        }

        int remainingSeconds = (int) Math.ceil(remainingMillis / 1000.0D);
        float progress = waitingCountdownTotal <= 0
                ? 1.0F
                : Math.min(1.0F, Math.max(0.0F, remainingSeconds / (float) waitingCountdownTotal));
        showQueuedBossBar(queued, messages.component("queue.bossbar-countdown",
                "map", plainMapName(),
                "count", String.valueOf(count),
                "time", formatCountdown(remainingSeconds)), progress);
    }

    private void showReadyBossBar(List<UUID> queued, int count) {
        showQueuedBossBar(queued, messages.component("queue.bossbar-ready",
                "map", plainMapName(),
                "count", String.valueOf(count)), 1.0F);
    }

    private void showQueuedBossBar(List<UUID> queued, Component title, float progress) {
        for (UUID id : queued) {
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.isOnline()) {
                waitingBossBar.show(player, title, progress);
            }
        }
    }

    private static String formatCountdown(int seconds) {
        int safe = Math.max(0, seconds);
        return String.format(Locale.ROOT, "%02d:%02d", safe / 60, safe % 60);
    }

    /**
     * 隐藏等待 BossBar 并取消当前倒计时。
     */
    public void hideWaitingBossBar() {
        waitingCountdownEndsAt = 0;
        waitingBossBar.hideAll();
    }

    /**
     * 插件禁用/重载时清理等待 BossBar。
     */
    public void shutdownWaiting() {
        hideWaitingBossBar();
    }

    /**
     * 对局是否真的有人玩：STARTING/PLAYING/MEETING 下如果连续 5 秒没有任何在线参与者，
     * 认为地图锁是异常的（例如开局异常、所有人掉线未触发清理），自动释放。
     *
     * 由 GameManager 的全局任务每秒调用一次。
     */
    public void checkMatchPlayers() {
        GameState current = state.get();
        if (current == GameState.WAITING || current == GameState.ENDING) {
            noPlayersSince = 0;
            return;
        }
        // 退出宽限期间即使暂时无人在线也先等待，交给宽限任务判断人数。
        if (!quitGraceTasks.isEmpty()) {
            noPlayersSince = 0;
            return;
        }
        if (hasOnlineParticipants()) {
            noPlayersSince = 0;
            return;
        }
        long now = System.currentTimeMillis();
        if (noPlayersSince == 0L) {
            noPlayersSince = now;
            return;
        }
        if (now - noPlayersSince < 5000L) {
            return;
        }
        noPlayersSince = 0L;
        plugin.getLogger().warning("[Game] 地图 " + map.id() + " 的 " + current
                + " 对局没有在线玩家，自动释放地图状态。");
        boolean ended = false;
        try {
            ended = forceEnd();
        } catch (Throwable error) {
            plugin.getLogger().log(Level.SEVERE, "[Game] 自动释放无人对局失败 map=" + map.id(), error);
        }
        if (!ended && state.get() != GameState.WAITING) {
            // forceEnd 在极端异常下也可能失败，至少解除地图锁。
            shapeshifters.clear();
            nameplates.stop();
            tabColors.stop();
            participants.clear();
            synchronized (queue) {
                queue.clear();
            }
            host.set(null);
            activeSettings = null;
            settings.set(defaultSettings);
            state.set(GameState.WAITING);
            hideWaitingBossBar();
            if (nametagHider != null) {
                nametagHider.showAll();
            }
            restoreLocatorBar();
        }
    }

    // ==================================================================================
    // 更换房主投票
    // ==================================================================================

    public boolean startHostVote(Player initiator, Player target) {
        if (state.get() != GameState.WAITING) {
            send(initiator, messages.chat("host.vote-not-queued"));
            return false;
        }
        if (!isQueued(initiator.getUniqueId())) {
            send(initiator, messages.chat("host.vote-not-queued"));
            return false;
        }
        if (isHost(initiator.getUniqueId())) {
            send(initiator, messages.chat("host.vote-host-cannot"));
            return false;
        }
        if (target == null || !isQueued(target.getUniqueId())) {
            send(initiator, messages.chat("host.vote-target-not-queued"));
            return false;
        }
        if (isHost(target.getUniqueId())) {
            send(initiator, messages.chat("host.vote-target-is-host"));
            return false;
        }

        int seconds = config.hostVoteDurationSeconds();
        HostVote vote = new HostVote(initiator.getUniqueId(), target.getUniqueId(), host.get());
        if (!hostVote.compareAndSet(null, vote)) {
            send(initiator, messages.chat("host.vote-active"));
            return false;
        }

        broadcast(messages.chat("host.vote-started",
                "player", initiator.getName(),
                "target", target.getName(),
                "seconds", String.valueOf(seconds)));
        hostVoteTask = scheduler.runGlobalLater(this::tallyHostVote, seconds * 20L);
        return true;
    }

    public boolean castHostVote(Player voter, boolean yes) {
        HostVote vote = hostVote.get();
        if (vote == null) {
            send(voter, messages.chat("host.vote-none"));
            return false;
        }
        if (!isQueued(voter.getUniqueId())) {
            send(voter, messages.chat("host.vote-not-queued"));
            return false;
        }
        UUID voterId = voter.getUniqueId();
        if (yes) {
            vote.yes.add(voterId);
            vote.no.remove(voterId);
        } else {
            vote.no.add(voterId);
            vote.yes.remove(voterId);
        }
        broadcast(messages.chat("host.vote-cast",
                "yes", String.valueOf(vote.yes.size()),
                "no", String.valueOf(vote.no.size())));
        return true;
    }

    private void tallyHostVote() {
        HostVote vote = hostVote.getAndSet(null);
        cancelHostVoteTask();
        if (vote == null) {
            return;
        }
        int online = onlineQueuedCount();
        boolean passed = isQueued(vote.target) && vote.yes.size() * 2 > online;
        if (passed) {
            host.set(vote.target);
            Player target = Bukkit.getPlayer(vote.target);
            String name = target == null ? "?" : target.getName();
            broadcast(messages.chat("host.vote-passed", "player", name));
            Consumer<GameRoom> listener = hostChangeListener;
            if (listener != null) {
                listener.accept(this);
            }
        } else {
            broadcast(messages.chat("host.vote-failed"));
        }
    }

    private void cancelHostVote() {
        HostVote vote = hostVote.getAndSet(null);
        if (vote == null) {
            return;
        }
        cancelHostVoteTask();
        broadcast(messages.chat("host.vote-cancelled"));
    }

    private void cancelHostVoteTask() {
        TaskHandle task = hostVoteTask;
        hostVoteTask = null;
        if (task != null) {
            task.cancel();
        }
    }

    // ==================================================================================
    // 开局
    // ==================================================================================

    public boolean hostStart() {
        if (!isLocked() && state.get() == GameState.WAITING) {
            return startMatch(false);
        }
        return false;
    }

    public boolean forceStart() {
        return startMatch(true);
    }

    /**
     * 开始一局。
     *
     * 必须在校验通过后才会切换状态；所有玩家状态修改都调度到实体线程。
     */
    public boolean startMatch(boolean forced) {
        // 原子地抢占状态，避免两个调用同时开局。
        if (!state.compareAndSet(GameState.WAITING, GameState.STARTING)) {
            broadcast(messages.chat("start.busy"));
            return false;
        }
        try {
            return startMatchInternal(forced);
        } catch (RuntimeException | LinkageError error) {
            // 热重载/反射/第三方插件异常时不能让房间卡在 STARTING。
            abortFailedStart(error);
            return false;
        }
    }

    private boolean startMatchInternal(boolean forced) {
        cancelHostVote();

        List<UUID> candidates = queuedPlayers();
        candidates.removeIf(id -> {
            Player player = Bukkit.getPlayer(id);
            return player == null || !player.isOnline();
        });
        if (candidates.isEmpty()) {
            state.set(GameState.WAITING);
            broadcast(messages.chat("start.no-players"));
            return false;
        }

        int required = requiredMin();
        if (!forced && candidates.size() < required) {
            state.set(GameState.WAITING);
            broadcast(messages.chat("start.not-ready", "min", String.valueOf(required)));
            return false;
        }

        World world = map.world();
        if (world == null) {
            state.set(GameState.WAITING);
            broadcast(messages.chat("start.world-missing", "map", map.id()));
            return false;
        }
        if (map.spawnPoints().size() < candidates.size()) {
            state.set(GameState.WAITING);
            broadcast(messages.chat("start.spawn-missing",
                    "spawns", String.valueOf(map.spawnPoints().size()),
                    "players", String.valueOf(candidates.size())));
            return false;
        }

        RoomSettings active = validateTasks();
        activeSettings = active;
        debugSolo.set(candidates.size() <= 1);

        Collections.shuffle(candidates, ThreadLocalRandom.current());
        List<SpawnPoint> spawns = new ArrayList<>(map.spawnPoints());
        Collections.shuffle(spawns, ThreadLocalRandom.current());

        int impostors = debugSolo.get()
                ? 0
                : calculateImpostorCount(candidates.size(), active.impostorMax());
        var random = ThreadLocalRandom.current();
        List<Role> assignedRoles = roles.assignRoles(Faction.IMPOSTOR, impostors, active, random);
        assignedRoles.addAll(roles.assignRoles(Faction.CREWMATE, candidates.size() - impostors, active, random));
        // Hats use seat colors; shuffle roles independently so the first colors cannot identify impostors.
        Collections.shuffle(assignedRoles, random);

        participants.clear();
        removedParticipants.clear();
        guardians.clear();
        shapeshifters.clear();
        for (int i = 0; i < candidates.size(); i++) {
            UUID id = candidates.get(i);
            Role role = assignedRoles.get(i);
            PlayerGameState participant = new PlayerGameState(id, role, spawns.get(i));
            participant.setMarkerColor(MARKER_COLORS[i % MARKER_COLORS.length]);
            participants.put(id, participant);
        }
        recordMatchStart();

        synchronized (queue) {
            queue.clear();
        }
        host.set(null);
        hideWaitingBossBar();

        for (PlayerGameState gameState : participants.values()) {
            Player player = gameState.player();
            if (player == null) {
                gameState.setOffline(true);
                continue;
            }
            scheduler.runAtEntity(player, () -> prepareParticipant(player, gameState, world));
        }

        startRemaining = Math.max(1, config.startCountdownSeconds());
        startTask = scheduler.runGlobalTimer(this::countdownTick, 20L, 20L);
        return true;
    }

    /**
     * 开局过程中的异常兜底：恢复玩家、释放地图锁，避免“没有人被传送但地图显示进行中”。
     */
    private void abortFailedStart(Throwable error) {
        plugin.getLogger().log(Level.SEVERE, "[Game] 开局异常 map=" + map.id(), error);
        cancelStartTask();
        noPlayersSince = 0;
        Component failedNotice = messages.chat("start.error");
        broadcast(failedNotice);
        broadcastParticipants(failedNotice);
        try {
            if (!participants.isEmpty()) {
                // 已经创建了参与者（可能已经清背包/传送），走完整清理恢复。
                forceEnd();
            } else {
                // 还没有参与者：保留仍然存在的排队队列，直接回到等待状态。
                activeSettings = null;
                debugSolo.set(false);
                state.set(GameState.WAITING);
                hideWaitingBossBar();
            }
        } catch (Throwable cleanupError) {
            plugin.getLogger().log(Level.SEVERE, "[Game] 开局失败后清理异常 map=" + map.id(), cleanupError);
            participants.clear();
            synchronized (queue) {
                queue.clear();
            }
            host.set(null);
            activeSettings = null;
            settings.set(defaultSettings);
            state.set(GameState.WAITING);
            hideWaitingBossBar();
        }
    }

    private RoomSettings validateTasks() {
        RoomSettings base = settings.get();
        int shortAvailable = countPoints("short");
        int longAvailable = map.longStartPoints().size();

        if (shortAvailable >= base.taskShort() && longAvailable >= base.taskLong()) {
            return base;
        }

        // 保留公共任务名额，未抽中或没有公共任务点时由任务分配补齐。
        RoomSettings clamped = base.withTasks(
                base.taskCommon(),
                Math.min(base.taskShort(), shortAvailable),
                Math.min(base.taskLong(), longAvailable)
        );
        broadcast(messages.chat("start.task-clamped"));
        return clamped;
    }

    private int countPoints(String category) {
        return (int) map.taskPoints().stream()
                .filter(point -> point.category().equalsIgnoreCase(category))
                .count();
    }

    private void prepareParticipant(Player player, PlayerGameState gameState, World world) {
        try {
            synchronized (gameState) {
                if (state.get() != GameState.STARTING || participants.get(gameState.playerId()) != gameState) {
                    return;
                }
                if (!player.isOnline()) {
                    gameState.setOffline(true);
                    return;
                }
                prepareInventory(player, gameState);
                stagePlayer(player, gameState, world);
            }
        } catch (RuntimeException error) {
            abortInventoryPreparation(player, gameState, error);
        }
    }

    private void prepareInventory(Player player, PlayerGameState gameState) {
        PlayerSnapshot snapshot = PlayerSnapshot.capture(player);
        recordInventorySnapshot(player, gameState, snapshot);
        gameState.setSnapshot(snapshot);
        snapshot.prepareForGame(player);
    }

    private void abortInventoryPreparation(Player player, PlayerGameState gameState, RuntimeException error) {
        scheduler.runGlobal(() -> {
            if (state.get().isRunning() && participants.get(gameState.playerId()) == gameState) {
                abortFailedStart(error);
            }
            PlayerStateResetter recovery = inventoryRecovery();
            if (recovery != null) {
                recovery.retryOnlineRecovery(player);
            }
        });
    }

    private void stagePlayer(Player player, PlayerGameState gameState, World world) {
        freeze.freeze(player, player.getLocation());
        sendRoleInfo(player, gameState);

        // 先发一次，保证传送期间也是失明的。
        applyStartEffects(player);

        Location entrance = gameState.entrance().toLocation(world);
        freeze.teleport(player, entrance, success -> scheduler.runAtEntity(player, () -> {
            if (state.get() != GameState.STARTING || !isCurrentOnlineParticipant(player, gameState)) {
                return;
            }
            if (!Boolean.TRUE.equals(success)) {
                player.sendMessage(messages.chat("start.teleport-failed"));
            } else if (gameState.markEntrySoundPlayed()) {
                var sound = config.gameEntrySound();
                if (sound.volume() > 0) {
                    player.playSound(sound, net.kyori.adventure.sound.Sound.Emitter.self());
                }
            }
            // 传送后把冻结原点更新为入场点
            freeze.freeze(player, entrance);
            if (config.worldBorderEnabled()) {
                PlayerWorldBorder.show(player, map.region(), config.worldBorderWarningDistance());
            }
            // 跨世界/维度传送会让客户端 respawn 并清空药水效果；
            // 传送完成后再补一次，避免 4 人中某个玩家没有失明。
            if (state.get() == GameState.STARTING) {
                applyStartEffects(player);
                scheduler.runAtEntityLater(player, () -> {
                    if (player.isOnline() && state.get() == GameState.STARTING) {
                        applyStartEffects(player);
                    }
                }, 20L);
            }
            long impostorCount = participants.values().stream()
                    .filter(participant -> participant.role().faction() == Faction.IMPOSTOR)
                    .count();
            Component subtitle = messages.component("start.subtitle")
                    .append(Component.text(" · ", NamedTextColor.DARK_GRAY))
                    .append(messages.component("start.impostor-count", "count", impostorCount));
            player.showTitle(Title.title(messages.component("start.title"), subtitle));
        }));
    }

    /**
     * 开局失明/黑暗：与倒计时一致。
     */
    private void applyStartEffects(Player player) {
        int effectTicks = Math.max(1, config.startCountdownSeconds()) * 20;
        PacketEffects.blindness(player, effectTicks);
        PacketEffects.darkness(player, effectTicks);
        // 同时写入真实药水状态：客户端跨世界 respawn 时服务端会重新下发，
        // 避免个别玩家在传送后丢掉纯发包效果。结束时会由 PacketEffects.clear 清除。
        player.addPotionEffect(new org.bukkit.potion.PotionEffect(
                org.bukkit.potion.PotionEffectType.BLINDNESS, effectTicks, 0, false, false, false));
        player.addPotionEffect(new org.bukkit.potion.PotionEffect(
                org.bukkit.potion.PotionEffectType.DARKNESS, effectTicks, 0, false, false, false));
    }

    private void sendRoleInfo(Player player, PlayerGameState gameState) {
        Role role = gameState.role();
        player.showTitle(Title.title(role.displayName(), messages.component("start.role-subtitle")));
        boolean impostor = role.faction() == Faction.IMPOSTOR;
        Role base = roles.baseRole(role.faction());
        if (role.id().equals(base.id())) {
            player.sendMessage(messages.chat(impostor ? "start.role-impostor" : "start.role-crewmate"));
        } else {
            player.sendMessage(messages.chat("start.special-role", "role", Text.plain(role.displayName()),
                    "faction", Text.plain(base.displayName())));
            role.description().forEach(player::sendMessage);
        }
        if (impostor) {
            String teammates = impostorTeammateNames(gameState);
            if (!teammates.isEmpty()) {
                player.sendMessage(messages.chat("start.teammates", "players", teammates));
            }
        }
    }

    public String impostorTeammateNames(PlayerGameState viewer) {
        if (participants.get(viewer.playerId()) != viewer || viewer.role().faction() != Faction.IMPOSTOR) {
            return "";
        }
        List<String> names = new ArrayList<>();
        for (PlayerGameState other : participants.values()) {
            if (other == viewer || other.role().faction() != Faction.IMPOSTOR) {
                continue;
            }
            Player teammate = other.player();
            names.add(teammate == null ? matchParticipantNames.getOrDefault(other.playerId(), "?") : teammate.getName());
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return String.join("、", names);
    }

    private void refreshImpostorScoreboards(UUID alreadyRefreshed) {
        if (taskManager == null) {
            return;
        }
        for (PlayerGameState state : participants.values()) {
            if (state.playerId().equals(alreadyRefreshed) || state.role().faction() != Faction.IMPOSTOR) {
                continue;
            }
            Player teammate = state.player();
            if (teammate != null) {
                scheduler.runAtEntity(teammate, () -> taskManager.refreshScoreboard(state));
            }
        }
    }

    private void countdownTick() {
        if (state.get() != GameState.STARTING) {
            cancelStartTask();
            return;
        }
        if (startRemaining == 1 && participants.values().stream()
                .anyMatch(player -> !player.isOffline() && player.snapshot() == null && player.player() != null)) {
            return;
        }
        startRemaining--;
        if (startRemaining <= 0) {
            cancelStartTask();
            finishStart();
            return;
        }
        Component actionBar = messages.component("start.countdown", "seconds", String.valueOf(startRemaining));
        for (PlayerGameState gameState : participants.values()) {
            Player player = gameState.player();
            if (player != null) {
                scheduler.runAtEntity(player, () -> player.sendActionBar(actionBar));
            }
        }
    }

    private void cancelStartTask() {
        TaskHandle task = startTask;
        startTask = null;
        if (task != null) {
            task.cancel();
        }
    }

    private void finishStart() {
        RoomSettings active;
        synchronized (sabotage) {
            if (!state.compareAndSet(GameState.STARTING, GameState.PLAYING)) {
                return;
            }
            active = activeSettings();
            long now = System.currentTimeMillis();
            startedAt = now;
            resetKillCooldown();
            meetingReadyAt = now + active.meetingStartupCooldown() * 1000L;
            sabotage.onRoundStart(now);
        }
        ghostGuard.start(this);

        for (PlayerGameState gameState : participants.values()) {
            Player player = gameState.player();
            if (player == null) {
                gameState.setOffline(true);
                continue;
            }
            scheduler.runAtEntity(player, () -> {
                if (!player.isOnline() || gameState.isOffline() || gameState.isDead() || state.get() != GameState.PLAYING) {
                    return;
                }
                freeze.unfreeze(player);
                PacketEffects.clear(player);
                GameAttributes.applyMoveSpeed(player, active.moveSpeed());
                giveGameItems(player, gameState);
                sabotage.onRoleChange(player);
                player.sendMessage(messages.chat("start.go"));
                player.showTitle(Title.title(
                        messages.component("start.go-title"),
                        Component.empty()
                ));
            });
        }
        // 对局内隐藏名字牌，并关闭原版玩家定位条，避免隔墙/小地图泄露位置。
        if (nametagHider != null) {
            List<String> names = new ArrayList<>();
            for (PlayerGameState gameState : participants.values()) {
                Player player = gameState.player();
                if (player != null) {
                    names.add(player.getName());
                }
            }
            nametagHider.hide(names);
        }
        World matchWorld = map.world();
        if (matchWorld != null) {
            try {
                previousLocatorBar = matchWorld.getGameRuleValue(GameRule.LOCATOR_BAR);
                matchWorld.setGameRule(GameRule.LOCATOR_BAR, false);
            } catch (Throwable ignored) {
                previousLocatorBar = null;
            }
        }
        if (taskManager != null) {
            taskManager.startGame();
        }
        ventManager.refreshAll();
        cameraManager.prepareDisplays();
        vision.start();
        nameplates.start();
        tabColors.start();
        killPreview.start();
        if (chat != null) {
            chat.onGameStart(this);
        }
    }

    public Component tabListName(UUID playerId, Component original) {
        return tabColors.name(playerId, original);
    }

    private void giveGameItems(Player player, PlayerGameState gameState) {
        var inventory = player.getInventory();
        Faction faction = gameState.role().faction();
        boolean impostor = faction == Faction.IMPOSTOR;
        removeGameItem(inventory, impostor ? CREWMATE_MEETING_BUTTON_SLOT : IMPOSTOR_MEETING_BUTTON_SLOT,
                Keys.MEETING_BUTTON);
        ItemStack button = createGameItem(
                Material.STONE_BUTTON,
                "start.item.meeting",
                meetingButtonLore(gameState),
                Keys.MEETING_BUTTON
        );
        inventory.setItem(meetingButtonSlot(faction), button);

        if (impostor) {
            ItemStack bone = createGameItem(
                    Material.BONE,
                    "start.item.kill",
                    List.of(messages.component("start.item.kill-lore")),
                    Keys.KILL_BONE
            );
            inventory.setItem(IMPOSTOR_KILL_SLOT, bone);
        } else {
            removeGameItem(inventory, IMPOSTOR_KILL_SLOT, Keys.KILL_BONE);
        }
        sabotage.giveMenuItem(player, gameState);
        giveColorMarker(player, gameState);
        cameraManager.giveMapItem(player, 4);
        if (ShapeshifterRole.ID.equals(gameState.role().id())) {
            inventory.setItem(5, createGameItem(Material.ECHO_SHARD, "shapeshifter.item",
                    List.of(messages.component("shapeshifter.lore")), Keys.SHAPESHIFT));
        } else {
            removeGameItem(inventory, 5, Keys.SHAPESHIFT);
        }
    }

    private static int meetingButtonSlot(Faction faction) {
        return faction == Faction.IMPOSTOR ? IMPOSTOR_MEETING_BUTTON_SLOT : CREWMATE_MEETING_BUTTON_SLOT;
    }

    private static void removeGameItem(PlayerInventory inventory, int slot, NamespacedKey key) {
        ItemStack item = inventory.getItem(slot);
        if (item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(key, PersistentDataType.BYTE)) {
            inventory.setItem(slot, null);
        }
    }

    private List<Component> meetingButtonLore(PlayerGameState gameState) {
        return List.of(
                messages.component("start.item.meeting-lore"),
                messages.component("start.item.meeting-uses-lore", "count", remainingEmergencyMeetings(gameState)),
                messages.component("start.item.meeting-vote-lore")
        );
    }

    boolean refreshMeetingButton(Player player, PlayerGameState gameState) {
        if (!isCurrentOnlineParticipant(player, gameState) || gameState.isDead()) {
            return false;
        }
        var inventory = player.getInventory();
        int slot = meetingButtonSlot(gameState.role().faction());
        ItemStack button = inventory.getItem(slot);
        ItemMeta meta = button == null ? null : button.getItemMeta();
        if (meta == null || !meta.getPersistentDataContainer().has(Keys.MEETING_BUTTON, PersistentDataType.BYTE)) {
            return false;
        }
        List<Component> lore = Text.uprightLines(meetingButtonLore(gameState));
        if (!lore.equals(meta.lore())) {
            meta.lore(lore);
            button.setItemMeta(meta);
            inventory.setItem(slot, button);
        }
        return true;
    }

    /**
     * 用染色皮革头盔给每名玩家一个唯一颜色标识，避免同皮肤玩家无法区分。
     */
    private void giveColorMarker(Player player, PlayerGameState gameState) {
        int rgb = gameState.markerColor();
        if (rgb < 0) {
            return;
        }
        player.getInventory().setHelmet(colorHelmet(rgb));
        ItemStack dye = new ItemStack(top.arcmc.amongus.util.PlayerColors.dye(rgb));
        dye.editMeta(dyeMeta -> {
            dyeMeta.displayName(Text.upright(messages.component("start.item.color", "color", top.arcmc.amongus.util.PlayerColors.name(rgb)))
                    .color(net.kyori.adventure.text.format.TextColor.color(rgb)));
            dyeMeta.lore(Text.uprightLines(List.of(messages.component("start.item.color-lore"))));
            dyeMeta.getPersistentDataContainer().set(Keys.COLOR_MARKER, PersistentDataType.BYTE, (byte) 1);
        });
        player.getInventory().setItem(3, dye);
    }

    public static ItemStack colorHelmet(int rgb) {
        ItemStack helmet = new ItemStack(Material.LEATHER_HELMET);
        ItemMeta meta = helmet.getItemMeta();
        if (meta instanceof org.bukkit.inventory.meta.LeatherArmorMeta leather) {
            leather.setColor(Color.fromRGB(rgb));
            leather.displayName(Text.upright(Component.text("颜色标识", NamedTextColor.GRAY)));
            // 绑定诅咒：对局内不能自行取下颜色头盔。
            leather.addEnchant(org.bukkit.enchantments.Enchantment.BINDING_CURSE, 1, true);
            leather.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP,
                    ItemFlag.HIDE_ENCHANTS);
            leather.getPersistentDataContainer().set(Keys.COLOR_MARKER,
                    org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1);
            helmet.setItemMeta(leather);
        }
        return helmet;
    }

    private ItemStack createGameItem(Material material, String nameKey, List<Component> lore, NamespacedKey key) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(Text.upright(messages.component(nameKey)));
            meta.lore(Text.uprightLines(lore));
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
            meta.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
            item.setItemMeta(meta);
        }
        return item;
    }

    // ==================================================================================
    // 击杀 / 死亡 / 胜负（阶段 3）
    // ==================================================================================

    private record KillTarget(PlayerGameState state, LivingEntity entity) {}

    public boolean isParticipantBody(Entity clicked) {
        if (clicked instanceof Player player) {
            return participants.containsKey(player.getUniqueId()) && killEntity(player) == player;
        }
        return clicked instanceof org.bukkit.entity.Mannequin
                && participants.keySet().stream().anyMatch(id -> cameraManager.bodyEntity(id) == clicked);
    }

    public boolean tryKill(Player impostor) {
        PlayerGameState killerState = eligibleKiller(impostor);
        if (killerState == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (!isKillReady(impostor.getUniqueId(), now)) {
            long remaining = Math.max(1L, (killerState.killReadyAt() - now + 999L) / 1000L);
            send(impostor, messages.chat("kill.cooldown", "seconds", String.valueOf(remaining)));
            return false;
        }

        double range = activeSettings().killRange();
        KillTarget target = findKillTarget(impostor, range);
        if (target == null) {
            send(impostor, messages.chat("kill.no-target", "range", String.format(Locale.ROOT, "%.1f", range)));
            return false;
        }
        return killPlayer(impostor, killerState, target);
    }

    Entity killPreviewTarget(Player impostor) {
        if (eligibleKiller(impostor) == null || !isKillReady(impostor.getUniqueId(), System.currentTimeMillis())) {
            return null;
        }
        var inventory = impostor.getInventory();
        if (!Keys.isKillBone(inventory.getItemInMainHand()) && !Keys.isKillBone(inventory.getItemInOffHand())) {
            return null;
        }
        KillTarget target = findKillTarget(impostor, activeSettings().killRange());
        return target == null ? null : target.entity();
    }

    private PlayerGameState eligibleKiller(Player impostor) {
        UUID id = impostor.getUniqueId();
        PlayerGameState killer = participants.get(id);
        if (state.get() != GameState.PLAYING || killer == null || killer.isDead() || killer.isOffline()
                || killer.role().faction() != Faction.IMPOSTOR || cameraManager.isWatching(id)
                || ventManager.isVenting(id) || shapeshifters.locked(id)) {
            return null;
        }
        return killer;
    }

    private KillTarget findKillTarget(Player impostor, double range) {
        UUID killerId = impostor.getUniqueId();
        Location origin = impostor.getLocation();
        Location eye = impostor.getEyeLocation();
        double bestDistance = range * range;
        double bestAim = Double.POSITIVE_INFINITY;
        KillTarget closest = null;
        KillTarget aimed = null;
        for (PlayerGameState targetState : participants.values()) {
            UUID id = targetState.playerId();
            if (id.equals(killerId) || targetState.role().faction() != Faction.CREWMATE
                    || targetState.isDead() || targetState.isOffline()) {
                continue;
            }
            Player candidate = targetState.player();
            LivingEntity entity = candidate == null ? null : killEntity(candidate);
            if (entity == null) {
                continue;
            }
            Location location = killLocation(candidate);
            if (location.getWorld() != origin.getWorld()) {
                continue;
            }
            double distance = origin.distanceSquared(location);
            if (distance <= range * range && impostor.canSee(entity) && hasClearKillSight(eye, location, entity)) {
                KillTarget candidateTarget = new KillTarget(targetState, entity);
                if (distance <= bestDistance) {
                    bestDistance = distance;
                    closest = candidateTarget;
                }
                // The crosshair must actually intersect the body; no angular aim assist.
                var hitbox = new org.bukkit.util.BoundingBox(location.getX() - 0.3D, location.getY(), location.getZ() - 0.3D,
                        location.getX() + 0.3D, location.getY() + entity.getEyeHeight() + 0.18D, location.getZ() + 0.3D);
                var hit = hitbox.rayTrace(eye.toVector(), eye.getDirection(), range + 2.0D);
                if (hit != null) {
                    double aimDistance = hit.getHitPosition().distanceSquared(eye.toVector());
                    if (aimDistance < bestAim) { bestAim = aimDistance; aimed = candidateTarget; }
                }
            }
        }
        return aimed != null ? aimed : closest;
    }

    private boolean hasClearKillSight(Location eye, Location targetFeet, LivingEntity target) {
        return hasClearKillSight(eye, targetFeet, target.getEyeHeight());
    }

    private boolean hasClearKillSight(Location eye, Location targetFeet, double eyeHeight) {
        World world = eye.getWorld();
        if (world == null || world != targetFeet.getWorld()) {
            return false;
        }
        var start = eye.toVector();
        var direction = targetFeet.toVector().setY(targetFeet.getY() + eyeHeight).subtract(start);
        double distance = direction.length();
        if (distance < 1e-6D) {
            return true;
        }
        direction.multiply(1.0D / distance);
        return !sabotage.blocksDoorSight(start, direction, distance)
                && world.rayTraceBlocks(eye, direction, distance, FluidCollisionMode.NEVER, true) == null;
    }

    private LivingEntity killEntity(Player player) {
        UUID id = player.getUniqueId();
        if (ventManager.isVenting(id)) {
            return null;
        }
        LivingEntity body = cameraManager.bodyEntity(id);
        if (body != null) {
            return body;
        }
        return cameraManager.isWatching(id) ? null : player;
    }

    private Location killLocation(Player player) {
        Location body = cameraManager.bodyLocation(player.getUniqueId());
        return body == null ? player.getLocation() : body;
    }

    private boolean killPlayer(Player killer, PlayerGameState killerState, KillTarget target) {
        PlayerGameState victimState = target.state();
        Location origin;
        Location deathLocation;
        double victimEyeHeight;
        Player victim;
        Optional<Role> victimAbilities;
        PlayerGameState protector;
        synchronized (victimState) {
            victim = victimState.player();
            if (eligibleKiller(killer) != killerState || participants.get(victimState.playerId()) != victimState
                    || victimState.role().faction() != Faction.CREWMATE || victimState.isOffline()
                    || victimState.isDead() || victim == null || killEntity(victim) != target.entity()
                    || !killer.canSee(target.entity())) {
                return false;
            }
            deathLocation = killLocation(victim);
            origin = killer.getLocation();
            victimEyeHeight = target.entity().getEyeHeight();
            double range = activeSettings().killRange();
            if (deathLocation.getWorld() != origin.getWorld() || deathLocation.distanceSquared(origin) > range * range
                    || !hasClearKillSight(killer.getEyeLocation(), deathLocation, victimEyeHeight)) {
                return false;
            }
            synchronized (guardians) {
                long now = System.currentTimeMillis();
                // 命中即消耗出刀者的个人冷却，破盾和击杀只走一次相同的扣除逻辑。
                if (state.get() != GameState.PLAYING
                        || !killerState.consumeKillCooldown(now, activeSettings().killCooldown() * 1000L)) {
                    return false;
                }
                protector = guardians.absorb(victimState, now);
                if (protector == null) {
                    victimState.setDead(true);
                    guardians.assign(victimState);
                }
            }
            victimAbilities = roleWithActiveAbilities(victimState);
        }
        if (protector != null) {
            killPreview.clear(killer);
            var sound = config.guardianShieldBreakSound();
            shieldBroken(killerState, deathLocation, sound, messages.chat("guardian.blocked",
                    "seconds", activeSettings().killCooldown()));
            shieldBroken(victimState, deathLocation, sound, messages.chat("guardian.protected"));
            shieldBroken(protector, deathLocation, sound, messages.chat("guardian.saved", "player", victim.getName()));
            return false;
        }
        double killerEyeHeight = killer.getEyeHeight();
        boolean lightsOut = sabotage.lightsDown();
        boolean exposedKill = victimAbilities.map(Role::exposesKill).orElse(false);
        ventManager.onPlayerDeath(victimState);
        vision.onTargetUnavailable(victimState.playerId());
        sabotage.onPlayerUnavailable(victim);
        vision.onViewerDeath(victim);
        boolean tasksWon = taskManager != null && taskManager.updateAfterDeath(victimState);
        if (chat != null) {
            chat.onPlayerDeath(victimState);
        }

        List<Player> aliveViewers = new ArrayList<>();
        for (PlayerGameState state : participants.values()) {
            if (state.isDead() || state.playerId().equals(victimState.playerId())) {
                continue;
            }
            Player viewer = state.player();
            if (viewer != null) {
                aliveViewers.add(viewer);
            }
        }

        killPreview.clear(killer);
        if (killer != null) {
            scheduler.runAtEntity(killer, () -> {
                if (killer.isOnline()) {
                    playKillSound(killer);
                    playKillParticles(killer, deathLocation);
                }
            });
            send(killer, messages.chat("kill.success", "player", victim == null ? "?" : victim.getName()));
        }

        Amongus owner = plugin instanceof Amongus amongus ? amongus : null;
        if (owner != null) {
            victimAbilities.ifPresent(role -> role.onDeath(new RoleContext(owner, this, victim, victimState)));
            if (killer != null) {
                roleWithActiveAbilities(killerState)
                        .ifPresent(role -> role.onKill(new RoleContext(owner, this, killer, killerState), victim));
            }
        }

        if (victim != null && participants.get(victimState.playerId()) == victimState) {
            visibility.hideFrom(victim, aliveViewers, viewer -> showWitnessedKill(viewer, killer, target.entity(),
                    origin, killerEyeHeight, deathLocation, victimEyeHeight, lightsOut));
            corpses.spawnCorpse(this, victim, deathLocation, exposedKill);
            if (exposedKill) {
                broadcastExposedKill(killerState.playerId(), victimState.playerId());
            }
        }

        PendingKillEnd finalKill = tasksWon
                ? endWithWinner("game.tasks-win", "tasks", true, true)
                : checkWin(true);
        if (victim != null) {
            String killerName = killer.getName();
            scheduler.runAtEntity(victim, () -> {
                if (!victim.isOnline() || participants.get(victimState.playerId()) != victimState) {
                    return;
                }
                if (finalKill != null) {
                    playFinalKillFeedback(finalKill, victim, killerName);
                }
                cameraManager.onKilled(victim, () -> {
                    if (!victim.isOnline() || participants.get(victimState.playerId()) != victimState) {
                        return;
                    }
                    playKillParticles(victim, deathLocation);
                    freeze.unfreeze(victim);
                    victim.setGameMode(GameMode.SPECTATOR);
                    victim.setInvulnerable(true);
                    victim.setFallDistance(0.0F);
                    victim.setFireTicks(0);
                    victim.getInventory().clear();
                    victim.closeInventory();
                    PacketEffects.clear(victim);
                    if (config.worldBorderEnabled() && !config.worldBorderShowDead()) {
                        PlayerWorldBorder.reset(victim);
                    }
                    if (finalKill == null) {
                        playKillSound(victim);
                        sendDeathNotice(victim, killerName);
                        guardians.remind(victim, victimState);
                    }
                });
            });
        }
        return true;
    }

    private void showWitnessedKill(Player viewer, Player killer, LivingEntity victimBody, Location origin,
                                   double killerEyeHeight, Location deathLocation, double victimEyeHeight,
                                   boolean lightsOut) {
        GameState phase = state.get();
        UUID viewerId = viewer.getUniqueId();
        PlayerGameState witness = participants.get(viewerId);
        if ((phase != GameState.PLAYING && phase != GameState.ENDING) || witness == null || witness.isOffline()
                || witness.isDead() || witness.role().faction() != Faction.CREWMATE || cameraManager.isWatching(viewerId)
                || !viewer.canSee(killer) || !viewer.canSee(victimBody)) {
            return;
        }
        Location eye = viewer.getEyeLocation();
        Location feet = viewer.getLocation();
        if (!canWitnessPlayer(viewer, eye, feet, origin, killerEyeHeight, lightsOut)
                || !canWitnessPlayer(viewer, eye, feet, deathLocation, victimEyeHeight, lightsOut)) {
            return;
        }

        Location start = origin.clone().add(0, 1.25D, 0);
        var slash = deathLocation.clone().add(0, 0.75D, 0).subtract(start).toVector();
        for (int point = 0; point <= 8; point++) {
            double progress = point / 8.0D;
            Location part = start.clone().add(slash.clone().multiply(progress));
            part.add(0, 0.8D * progress * (1 - progress), 0);
            viewer.spawnParticle(Particle.DUST, part, 1, 0, 0, 0, 0, KILL_SLASH, true);
        }
    }

    private boolean canWitnessPlayer(Player viewer, Location eye, Location feet, Location target, double eyeHeight,
                                     boolean lightsOut) {
        if (eye.getWorld() != target.getWorld()) {
            return false;
        }
        double distanceSquared = feet.distanceSquared(target);
        if (!vision.allowsDistance(Faction.CREWMATE, distanceSquared)
                || (lightsOut && distanceSquared > WITNESS_LIGHTS_OUT_DISTANCE_SQUARED)
                || !viewer.isChunkSent(Chunk.getChunkKey(target.getBlockX() >> 4, target.getBlockZ() >> 4))) {
            return false;
        }
        var direction = target.toVector().setY(target.getY() + eyeHeight).subtract(eye.toVector());
        if (direction.lengthSquared() > 1e-6D && eye.getDirection().dot(direction.normalize()) < WITNESS_VIEW_COSINE) {
            return false;
        }
        return hasClearKillSight(eye, target, eyeHeight);
    }

    private void broadcastExposedKill(UUID killerId, UUID victimId) {
        for (PlayerGameState state : participants.values()) {
            UUID viewerId = state.playerId();
            if (viewerId.equals(killerId) || viewerId.equals(victimId)) {
                continue;
            }
            Player viewer = state.player();
            if (viewer != null) {
                scheduler.runAtEntity(viewer, () -> {
                    if (viewer.isOnline() && participants.get(viewerId) == state) {
                        playKillSound(viewer);
                    }
                });
            }
        }
    }

    private void shieldBroken(PlayerGameState participant, Location feet,
                              net.kyori.adventure.sound.Sound sound, Component message) {
        Player viewer = participant.player();
        if (viewer == null) return;
        scheduler.runAtEntity(viewer, () -> {
            if (participant.player() != viewer || participants.get(participant.playerId()) != participant) return;
            viewer.sendMessage(message);
            if (sound.volume() > 0) {
                viewer.playSound(sound, net.kyori.adventure.sound.Sound.Emitter.self());
            }
            // 监控或俯视期间也以留在原地的身体为中心，音效只发给当事人。
            if (viewer.getWorld() == feet.getWorld()) {
                Location center = feet.clone().add(0, 1.05D, 0);
                viewer.spawnParticle(Particle.DUST, center, 22, 0.42D, 0.52D, 0.42D, 0, SHIELD_DUST, true);
                viewer.spawnParticle(Particle.BLOCK, center, 38, 0.34D, 0.46D, 0.34D, 0.18D,
                        Material.LIGHT_BLUE_STAINED_GLASS.createBlockData(), true);
            }
            if (taskManager != null && taskManager.isStarted() && state.get() == GameState.PLAYING) {
                taskManager.refreshScoreboard(participant);
            }
        });
    }

    private static void playKillSound(Player player) {
        var sound = net.kyori.adventure.sound.Sound.sound(Sound.ENTITY_BAT_DEATH,
                net.kyori.adventure.sound.Sound.Source.MASTER, 1.0F, 1.0F);
        player.playSound(sound, net.kyori.adventure.sound.Sound.Emitter.self());
    }

    private static void playKillParticles(Player viewer, Location deathLocation) {
        if (viewer.getWorld() != deathLocation.getWorld()) {
            return;
        }
        Location center = deathLocation.clone().add(0, 0.9D, 0);
        viewer.spawnParticle(Particle.DUST, center, 14, 0.28D, 0.32D, 0.28D, 0, KILL_DUST, true);
        viewer.spawnParticle(Particle.SMOKE, center, 6, 0.22D, 0.28D, 0.22D, 0.02D, null, true);
    }

    private void playFinalKillFeedback(PendingKillEnd end, Player victim, String killerName) {
        synchronized (sabotage) {
            if (pendingKillEnd != end || end.feedbackStarted) {
                return;
            }
            end.feedbackStarted = true;
        }
        try {
            playKillSound(victim);
            sendDeathNotice(victim, killerName);
        } finally {
            scheduleKillEnd(end, false, LAST_KILL_SOUND_TICKS);
        }
    }

    private void sendDeathNotice(Player victim, String killerName) {
        victim.sendMessage(messages.chat("death.killed")
                .append(Component.space())
                .append(messages.component("death.killer", "killer", killerName)));
    }

    public void checkWin() {
        checkWin(false);
    }

    private PendingKillEnd checkWin(boolean fromKill) {
        if (debugSolo.get() || state.get() != GameState.PLAYING) {
            return null;
        }
        long impostors = aliveImpostorCount();
        long crew = aliveCrewCount();
        if (impostors == 0) {
            return endWithWinner("game.crew-win", "game.crew-win", false, fromKill);
        }
        if (impostors >= crew) {
            return endWithWinner("game.impostor-win", "game.impostor-win", false, fromKill);
        }
        return null;
    }

    /**
     * 任务全部完成，普通人胜利。
     */
    public void winByTasks() {
        endWithWinner("game.tasks-win", "tasks", true);
    }

    public void winBySabotage() {
        endWithWinner(null, null, false);
    }

    private void endWithWinner(String messageKey, String reason, boolean onlyPlaying) {
        endWithWinner(messageKey, reason, onlyPlaying, false);
    }

    private PendingKillEnd endWithWinner(String messageKey, String reason, boolean onlyPlaying, boolean fromKill) {
        PendingKillEnd delayedEnd = fromKill ? new PendingKillEnd() : null;
        synchronized (sabotage) {
            GameState phase = state.get();
            if (phase != GameState.PLAYING && (onlyPlaying || phase != GameState.MEETING)) {
                return null;
            }
            String expiredWin = sabotage.expiredWinMessage();
            if (expiredWin != null) {
                messageKey = expiredWin;
                reason = expiredWin;
            }
            if (messageKey == null || !claimEnd(messageKey, reason)) {
                return null;
            }
            pendingKillEnd = delayedEnd;
        }
        plugin.getLogger().info("[Game] 胜负判定 map=" + map.id()
                + " result=" + messageKey
                + " aliveImpostors=" + aliveImpostorCount()
                + " aliveCrew=" + aliveCrewCount());
        broadcastParticipants(messages.chat(messageKey));
        if (delayedEnd == null) {
            finishEnd();
        } else {
            // 实体调度任务可能因受害者掉线而被丢弃，仍须完成对局清理。
            scheduleKillEnd(delayedEnd, true, LAST_KILL_FEEDBACK_TIMEOUT_TICKS);
        }
        return delayedEnd;
    }

    private void scheduleKillEnd(PendingKillEnd expected, boolean onlyIfNoFeedback, long delayTicks) {
        try {
            scheduler.runGlobalLater(() -> finishKillEnd(expected, onlyIfNoFeedback), delayTicks);
        } catch (RuntimeException error) {
            finishKillEnd(expected, false);
            plugin.getLogger().log(Level.WARNING, "[Game] 无法延迟击杀结算，已立即清理 map=" + map.id(), error);
        }
    }

    private void finishKillEnd(PendingKillEnd expected, boolean onlyIfNoFeedback) {
        synchronized (sabotage) {
            if (pendingKillEnd != expected || (onlyIfNoFeedback && expected.feedbackStarted)) {
                return;
            }
            pendingKillEnd = null;
        }
        finishEnd();
    }

    public void reportCorpse(Player reporter) {
        reportCorpse(reporter, null);
    }

    public boolean tryReportTargetedCorpse(Player player) {
        UUID playerId = player.getUniqueId();
        PlayerGameState participant = participants.get(playerId);
        if (state.get() != GameState.PLAYING || !player.isOnline() || cameraManager.isWatching(playerId)
                || ventManager.isVenting(player) || participant == null) {
            return false;
        }
        CorpseManager.Corpse corpse = corpses.targetedCorpse(this, player);
        if (corpse == null || corpses.byInteraction(corpse.interaction().entityId()) != corpse) {
            return false;
        }
        // Kill interactions can reach the corpse spawned by the same click or swing.
        if (participant.role().faction() == Faction.IMPOSTOR
                && (Keys.isKillBone(player.getInventory().getItemInMainHand())
                || Keys.isKillBone(player.getInventory().getItemInOffHand()))) {
            if (participant.markBoneReportHint()) {
                send(player, messages.chat("meeting.report-holding-bone"));
            }
            return false;
        }
        reportCorpse(player, corpse.ownerName());
        return true;
    }

    public void reportCorpse(Player reporter, String corpseOwnerName) {
        if (cameraManager.isWatching(reporter.getUniqueId())) {
            return;
        }
        if (state.get() == GameState.MEETING) {
            meetingManager.openVoteGui(reporter);
            return;
        }
        if (state.get() != GameState.PLAYING) {
            send(reporter, messages.chat("meeting.not-now"));
            return;
        }
        PlayerGameState reporterState = participants.get(reporter.getUniqueId());
        if (reporterState == null || reporterState.isDead()) {
            send(reporter, messages.chat("meeting.dead-cannot-report"));
            return;
        }
        meetingManager.start(MeetingManager.MeetingReason.REPORT, reporter, corpseOwnerName);
    }

    public void tryStartMeeting(Player player) {
        if (cameraManager.isWatching(player.getUniqueId())) {
            return;
        }
        if (state.get() == GameState.MEETING) {
            meetingManager.openVoteGui(player);
            return;
        }
        if (state.get() != GameState.PLAYING) {
            send(player, messages.chat("meeting.not-now"));
            return;
        }
        PlayerGameState playerState = participants.get(player.getUniqueId());
        if (playerState == null || playerState.isDead()) {
            send(player, messages.chat("meeting.dead-cannot-report"));
            return;
        }
        if (sabotage.blocksEmergencyMeeting()) {
            send(player, messages.chat("sabotage.meeting-blocked"));
            return;
        }
        if (!inMeetingRegion(player.getLocation())) {
            send(player, messages.chat("meeting.outside-region"));
            return;
        }
        long now = System.currentTimeMillis();
        if (!isMeetingReady(now)) {
            long remaining = Math.max(1L, (meetingReadyAt - now + 999L) / 1000L);
            send(player, messages.chat("meeting.cooldown", "seconds", String.valueOf(remaining)));
            return;
        }
        if (meetingManager.start(MeetingManager.MeetingReason.EMERGENCY, player)) {
            send(player, messages.chat("meeting.emergency-remaining", "count", remainingEmergencyMeetings(playerState)));
        }
    }

    public static int calculateImpostorCount(int players, int maxImpostors) {
        if (players <= 1) {
            return 0;
        }
        int calculated = (int) Math.floor(players / 4.0D);
        return Math.max(1, Math.min(Math.max(1, maxImpostors), calculated));
    }

    private int requiredMin() {
        return Math.max(config.minPlayers(), map.minPlayers());
    }

    // ==================================================================================
    // 结束 / 掉线
    // ==================================================================================

    /**
     * 强制结束并完整清理。
     */
    public boolean forceEnd() {
        synchronized (sabotage) {
            if (pendingKillEnd != null) {
                pendingKillEnd = null;
            } else if (!claimEnd(null, "force-end")) {
                return false;
            }
        }
        finishEnd();
        return true;
    }

    private boolean claimEnd(String winner, String reason) {
        GameState previous = state.getAndUpdate(phase ->
                phase == GameState.WAITING || phase == GameState.ENDING ? phase : GameState.ENDING);
        if (previous == GameState.WAITING || previous == GameState.ENDING) {
            return false;
        }
        if (winner != null || matchEndReason == null || matchEndReason.isBlank()) {
            matchWinner = winner;
            matchEndReason = reason;
        }
        return true;
    }

    private void finishEnd() {
        shapeshifters.clear();
        sabotage.clear();
        cancelStartTask();
        cancelHostVote();
        cancelAllQuitGraces();
        vision.stop();
        nameplates.stop();
        tabColors.stop();
        killPreview.stop();
        ventManager.clearAll();
        cameraManager.clearDisplays();
        meetingManager.abort();
        if (taskManager != null) {
            taskManager.stopGame();
        }
        if (chat != null) {
            chat.onGameEnd(this);
        }
        ghostGuard.stop();
        corpses.destroyAll(this);

        List<PlayerGameState> states = new ArrayList<>(participants.values());
        CompletableFuture<Long> recordFuture = matchRecordFuture;
        String winner = matchWinner;
        PlayerStateResetter recovery = inventoryRecovery();
        Map<UUID, Player> onlineAtEnd = new java.util.HashMap<>();
        for (PlayerGameState gameState : states) {
            synchronized (gameState) {
                Player player = gameState.player();
                if (player != null) {
                    onlineAtEnd.put(gameState.playerId(), player);
                    if (recovery != null && gameState.snapshot() != null) {
                        recovery.reserveOnlineRestore(player);
                    }
                }
            }
        }
        if (!onlineAtEnd.isEmpty()) {
            Component reveal = roleReveal(states);
            onlineAtEnd.values().forEach(player -> send(player, reveal));
        }
        guardians.clear();
        removedParticipants.clear();
        participants.clear();
        recordMatchFinish(states);

        // 恢复名字牌与定位条。
        if (nametagHider != null) {
            List<String> names = new ArrayList<>();
            for (PlayerGameState gameState : states) {
                Player player = gameState.player();
                if (player != null) {
                    names.add(player.getName());
                }
            }
            nametagHider.show(names);
        }
        restoreLocatorBar();

        for (PlayerGameState gameState : states) {
            Player player = onlineAtEnd.get(gameState.playerId());
            if (player == null) {
                gameState.setOffline(true);
                continue;
            }
            Faction faction = gameState.role().faction();
            Runnable afterReturn = () -> {
                if (winner != null) {
                    // Let the client finish a possible world change before sending the sound.
                    scheduler.runAtEntityLater(player, () -> playMatchResultSound(player, winner, faction), 2L);
                }
            };
            scheduler.runAtEntity(player, () -> cameraManager.stopForTransition(player, () -> {
                freeze.unfreeze(player);
                PacketEffects.clear(player);
                if (config.worldBorderEnabled()) {
                    PlayerWorldBorder.reset(player);
                }
                visibility.showToAllOnline(player);
                PlayerSnapshot snapshot = gameState.snapshot();
                if (snapshot != null) {
                    restoreOnlineInventory(player, snapshot, recordFuture, afterReturn);
                } else {
                    afterReturn.run();
                }
                player.sendMessage(messages.chat("game.force-ended"));
            }));
        }

        synchronized (queue) {
            queue.clear();
        }
        host.set(null);
        hideWaitingBossBar();
        activeSettings = null;
        settings.set(defaultSettings);
        debugSolo.set(false);
        startedAt = 0;
        meetingReadyAt = 0;
        state.set(GameState.WAITING);
    }

    private Component roleReveal(List<PlayerGameState> states) {
        Map<UUID, PlayerGameState> roster = new java.util.HashMap<>(removedParticipants);
        states.forEach(player -> roster.put(player.playerId(), player));
        var result = Component.text().append(messages.chat("game.roles-revealed"));
        roster.values().stream()
                .sorted(Comparator.comparing(this::participantName, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(PlayerGameState::playerId))
                .forEach(player -> result.append(Component.newline()).append(
                        messages.component("game.roles-revealed-line", "player", participantName(player))
                                .replaceText(text -> text.matchLiteral("{role}").replacement(player.role().displayName())))
                        .append(guardians.isAngel(player) ? Component.text(" → ")
                                .append(roles.get(GuardianAngelRole.ID).displayName()) : Component.empty()));
        return result.build();
    }

    private void playMatchResultSound(Player player, String winner, Faction faction) {
        String result = matchResultFor(winner, faction);
        if (!player.isOnline() || result.equals("ABORTED")) {
            return;
        }
        var sound = config.matchResultSound(result.equals("WIN"));
        if (sound.volume() > 0) {
            player.playSound(sound, net.kyori.adventure.sound.Sound.Emitter.self());
        }
    }

    private String participantName(PlayerGameState state) {
        Player player = state.player();
        return player == null ? matchParticipantNames.getOrDefault(state.playerId(), state.playerId().toString())
                : player.getName();
    }

    /**
     * 恢复对局前世界的玩家定位条设置。
     */
    private void restoreLocatorBar() {
        Boolean previous = previousLocatorBar;
        if (previous == null) {
            return;
        }
        previousLocatorBar = null;
        World world = map.world();
        if (world == null) {
            return;
        }
        try {
            world.setGameRule(GameRule.LOCATOR_BAR, previous);
        } catch (Throwable ignored) {
        }
    }

    /**
     * debug 强制释放地图占用。
     */
    public boolean forceRelease() {
        if (state.get() != GameState.WAITING) {
            return forceEnd();
        }
        boolean changed = false;
        if (!queue.isEmpty()) {
            changed = true;
            synchronized (queue) {
                queue.clear();
            }
        }
        cancelHostVote();
        host.set(null);
        hideWaitingBossBar();
        settings.set(defaultSettings);
        return changed;
    }

    /** 宽限期内保留玩家的存活状态和对局物品。 */
    public boolean handleQuit(Player player) {
        UUID playerId = player.getUniqueId();
        PlayerGameState gameState = participants.get(playerId);
        if (gameState == null) {
            return false;
        }
        int seconds = config.disconnectGraceSeconds();
        QuitGrace grace;
        synchronized (gameState) {
            if (gameState.isOffline() && quitGraceTasks.containsKey(playerId)) {
                return true;
            }
            if (!state.get().isRunning() || participants.get(playerId) != gameState) {
                return false;
            }
            gameState.setOffline(true);
            Location cameraOrigin = cameraManager.onQuit(player);
            ventManager.onQuit(player);
            freeze.unfreeze(player);
            boolean saveInventory = seconds > 0 && !gameState.isDead() && gameState.snapshot() != null;
            grace = new QuitGrace(System.currentTimeMillis() + seconds * 1000L,
                    saveInventory ? PlayerSnapshot.capture(player) : null,
                    saveInventory ? player.getInventory().getHeldItemSlot() : -1, cameraOrigin);
            quitGraceTasks.put(playerId, grace);
        }
        guardians.disconnect(gameState);
        shapeshifters.disconnect(gameState);
        ghostGuard.onQuit(playerId);
        nameplates.forgetPlayer(player);
        tabColors.forget(player);
        corpses.forgetViewer(this, playerId);
        vision.onViewerQuit(playerId);
        killPreview.forget(playerId);
        vision.onTargetUnavailable(player.getUniqueId());
        waitingBossBar.forget(player.getUniqueId());
        if (nametagHider != null) {
            nametagHider.show(player);
        }
        sabotage.onPlayerUnavailable(player);
        recordPlayerLeft(gameState);
        meetingManager.onQuit(playerId);
        if (taskManager != null) {
            taskManager.onPlayerQuit(player.getUniqueId());
        }
        if (chat != null) {
            chat.onPlayerQuit(player);
        }
        // 对局继续时保留原快照；结算统一恢复在线背包和离线存档。
        broadcastParticipants(messages.chat("game.player-left", "player", player.getName()));
        if (state.get().isRunning() && quitGraceTasks.get(playerId) == grace) {
            if (seconds > 0) {
                broadcastParticipants(messages.chat("game.quit-grace",
                        "player", player.getName(), "seconds", String.valueOf(seconds)));
            }
            scheduleQuitGrace(playerId, grace);
        }
        return true;
    }

    /**
     * 玩家退出后等待重连；超时仍未回来则检测剩余人数是否足够继续对局。
     */
    private void scheduleQuitGrace(UUID playerId, QuitGrace grace) {
        long remaining = grace.deadline - System.currentTimeMillis();
        if (remaining <= 0) {
            evaluateQuitGrace(playerId, grace);
            return;
        }
        grace.task = scheduler.runGlobalLater(() -> evaluateQuitGrace(playerId, grace), (remaining + 49L) / 50L);
    }

    private void evaluateQuitGrace(UUID playerId, QuitGrace grace) {
        PlayerGameState gameState = participants.get(playerId);
        if (gameState == null) {
            return;
        }
        synchronized (gameState) {
            if (!state.get().isRunning() || !gameState.isOffline() || quitGraceTasks.get(playerId) != grace) {
                return;
            }
            if (System.currentTimeMillis() < grace.deadline) {
                scheduleQuitGrace(playerId, grace);
                return;
            }
            quitGraceTasks.remove(playerId, grace);
            gameState.setDead(true);
        }
        finishQuitGrace(playerId);
    }

    private void finishQuitGrace(UUID playerId) {
        // 确认不再回来后，把该玩家的任务（含已完成）从全局计数中移除，
        // 降低剩余玩家需要完成的任务总数。
        if (taskManager != null) {
            taskManager.dropPlayerTasks(playerId);
        }
        GameState current = state.get();
        if (!current.isRunning()) {
            // 移除任务后可能已经触发任务胜利并结束对局。
            return;
        }
        int online = onlineParticipantCount();
        int required = requiredMin();
        if (online < required) {
            if (!quitGraceTasks.isEmpty()) {
                return;
            }
            plugin.getLogger().info("[Game] 退出宽限结束，剩余人数不足 map=" + map.id()
                    + " online=" + online + " min=" + required);
            broadcastParticipants(messages.chat("game.not-enough-players",
                    "online", String.valueOf(online), "min", String.valueOf(required),
                    "seconds", String.valueOf(config.disconnectGraceSeconds())));
            matchEndReason = "not-enough-players";
            forceEnd();
            return;
        }
        if (current == GameState.PLAYING) {
            checkWin();
        }
    }

    private void cancelAllQuitGraces() {
        quitGraceTasks.values().forEach(QuitGrace::cancel);
        quitGraceTasks.clear();
    }

    /**
     * debug：直接修改对局内玩家的身份（impostor / crewmate）。
     *
     * 对局中会同步处理击杀物品、任务、管道高亮与胜负判定。
     */
    public boolean debugSetRole(Player player, String roleId) {
        if (player == null || roleId == null) {
            return false;
        }
        PlayerGameState participant = participants.get(player.getUniqueId());
        if (participant == null) {
            return false;
        }
        Role role = roles.get(roleId);
        if (role == null || role.assignedOnDeath()) {
            return false;
        }
        if (participant.role() != null && participant.role().id().equalsIgnoreCase(role.id())) {
            return true;
        }
        scheduler.runAtEntity(player, () -> applyRoleChange(player, participant, role));
        return true;
    }

    private void applyRoleChange(Player player, PlayerGameState participant, Role role) {
        if (!player.isOnline() || !participants.containsKey(player.getUniqueId())) {
            return;
        }
        if (participant.isOffline()) {
            return;
        }
        if (cameraManager.isWatching(player.getUniqueId())) {
            cameraManager.returnToConsole(player, () -> applyRoleChange(player, participant, role));
            return;
        }
        GameState current = this.state.get();
        // 先退出管道，避免换成普通人后还留在管道/隐身状态。
        shapeshifters.disconnect(participant);
        ventManager.onQuit(player);
        Faction previousFaction;
        synchronized (participant) {
            previousFaction = participant.role().faction();
            participant.setRole(role);
        }

        boolean running = current == GameState.PLAYING || current == GameState.MEETING;
        if (running) {
            if (taskManager != null) {
                if (role.faction() == Faction.IMPOSTOR) {
                    taskManager.assignFakeTasksFor(participant);
                } else {
                    taskManager.assignTasksFor(participant);
                }
            }
            if (participant.isDead()) {
                removeGameItem(player.getInventory(), IMPOSTOR_KILL_SLOT, Keys.KILL_BONE);
            } else {
                giveGameItems(player, participant);
            }
        }
        sabotage.onRoleChange(player);
        ventManager.refresh(participant);
        if (taskManager != null) {
            taskManager.refreshScoreboard(participant);
        }
        sendRoleInfo(player, participant);
        if (previousFaction != role.faction()) {
            refreshImpostorScoreboards(participant.playerId());
        }
        if (current == GameState.PLAYING) {
            checkWin();
        }
        plugin.getLogger().info("[Debug] 修改身份 map=" + map.id()
                + " player=" + player.getName() + " role=" + role.id());
    }

    /**
     * debug/resetplayer 使用：把玩家彻底移出当前对局，恢复快照，不再保留重连身份。
     */
    public boolean debugRemovePlayer(Player player) {
        if (player == null) {
            return false;
        }
        UUID playerId = player.getUniqueId();
        PlayerGameState gameState = participants.remove(playerId);
        if (gameState == null) {
            return false;
        }
        removedParticipants.put(playerId, gameState);
        guardians.disconnect(gameState);
        shapeshifters.disconnect(gameState);
        ghostGuard.onQuit(playerId);
        nameplates.forgetPlayer(player);
        tabColors.forget(player);
        corpses.forgetViewer(this, playerId);
        QuitGrace grace = quitGraceTasks.remove(playerId);
        if (grace != null) {
            grace.cancel();
        }
        ventManager.onQuit(player);
        vision.onViewerQuit(player.getUniqueId());
        killPreview.clear(player);
        if (gameState.role().faction() == Faction.IMPOSTOR) {
            refreshImpostorScoreboards(playerId);
        }
        vision.onTargetUnavailable(player.getUniqueId());
        waitingBossBar.forget(player.getUniqueId());
        if (nametagHider != null) {
            nametagHider.show(player);
        }
        gameState.setOffline(true);
        gameState.setDead(true);
        sabotage.onPlayerUnavailable(player);
        recordPlayerLeft(gameState);
        meetingManager.onQuit(playerId);
        if (taskManager != null) {
            taskManager.onPlayerQuit(playerId);
        }
        if (chat != null) {
            chat.onPlayerQuit(player);
        }
        PlayerSnapshot snapshot = gameState.snapshot();
        CompletableFuture<Long> recordFuture = matchRecordFuture;
        PlayerStateResetter recovery = inventoryRecovery();
        if (snapshot != null && recovery != null) {
            recovery.reserveOnlineRestore(player);
        }
        scheduler.runAtEntity(player, () -> cameraManager.stopForTransition(player, () -> {
            freeze.unfreeze(player);
            PacketEffects.clear(player);
            if (config.worldBorderEnabled()) {
                PlayerWorldBorder.reset(player);
            }
            visibility.showToAllOnline(player);
            if (snapshot != null) {
                restoreOnlineInventory(player, snapshot, recordFuture, () -> {});
            }
        }));
        broadcastParticipants(messages.chat("game.player-left", "player", player.getName()));
        if (participants.isEmpty()
                || participants.values().stream().allMatch(PlayerGameState::isOffline)) {
            forceEnd();
        } else if (state.get() == GameState.PLAYING) {
            checkWin();
        }
        return true;
    }

    public boolean handleReconnect(Player player) {
        UUID playerId = player.getUniqueId();
        PlayerGameState gameState = participants.get(playerId);
        if (gameState == null) {
            return false;
        }
        QuitGrace grace;
        boolean expired;
        synchronized (gameState) {
            if (!gameState.isOffline() || !state.get().isRunning() || participants.get(playerId) != gameState) {
                return false;
            }
            grace = quitGraceTasks.remove(playerId);
            expired = grace == null || System.currentTimeMillis() >= grace.deadline;
            if (expired) {
                gameState.setDead(true);
            }
            gameState.setOffline(false);
        }
        if (grace != null) {
            grace.cancel();
        }
        recordPlayerReconnected(playerId);
        if (expired && grace != null) {
            finishQuitGrace(playerId);
        }
        scheduler.runAtEntity(player, () -> restoreReconnect(player, gameState, grace));
        return true;
    }

    private void restoreReconnect(Player player, PlayerGameState gameState, QuitGrace grace) {
        if (!isCurrentOnlineParticipant(player, gameState)) {
            return;
        }
        try {
            synchronized (gameState) {
                if (!isCurrentOnlineParticipant(player, gameState)) {
                    return;
                }
                if (gameState.snapshot() == null) {
                    prepareInventory(player, gameState);
                }
            }
        } catch (RuntimeException error) {
            abortInventoryPreparation(player, gameState, error);
            return;
        }
        GameState phase = state.get();
        freeze.unfreeze(player);
        PacketEffects.clear(player);
        player.setFallDistance(0.0F);
        player.setInvulnerable(true);
        if (gameState.isDead()) {
            player.setGameMode(GameMode.SPECTATOR);
            player.getInventory().clear();
        } else {
            player.setGameMode(GameMode.ADVENTURE);
            player.setAllowFlight(false);
            player.setFlying(false);
            player.setGravity(true);
            if (grace != null && grace.inventory != null) {
                grace.inventory.restoreInventory(player);
                player.getInventory().setHeldItemSlot(grace.heldSlot);
            }

            World world = map.world();
            if (phase == GameState.STARTING && world != null) {
                stagePlayer(player, gameState, world);
            } else if (phase != GameState.STARTING) {
                GameAttributes.applyMoveSpeed(player, activeSettings().moveSpeed());
                if (!refreshMeetingButton(player, gameState)
                        && !gameState.isDead() && isCurrentOnlineParticipant(player, gameState)) {
                    giveGameItems(player, gameState);
                }
                if (phase == GameState.MEETING) {
                    meetingManager.onPlayerReconnect(player, gameState);
                } else if ((grace == null || grace.cameraOrigin == null)
                        && world != null && (player.getWorld() != world || !map.region().contains(player.getLocation()))) {
                    scheduler.teleportAsync(player, gameState.entrance().toLocation(world), ignored ->
                            scheduler.runAtEntity(player, () -> refreshReconnect(player, gameState)));
                    return;
                }
            }
        }
        if (phase == GameState.PLAYING && grace != null && grace.cameraOrigin != null) {
            scheduler.teleportAsync(player, grace.cameraOrigin, ignored ->
                    scheduler.runAtEntity(player, () -> refreshReconnect(player, gameState)));
            return;
        }
        refreshReconnect(player, gameState);
    }

    private boolean isCurrentOnlineParticipant(Player player, PlayerGameState gameState) {
        return player.isOnline() && state.get().isRunning() && !gameState.isOffline()
                && participants.get(gameState.playerId()) == gameState;
    }

    public boolean keepInsideMap(Player player, Location target) {
        return ghostGuard.keepInside(this, player, participants.get(player.getUniqueId()), target);
    }

    private void refreshReconnect(Player player, PlayerGameState gameState) {
        if (!isCurrentOnlineParticipant(player, gameState)) {
            return;
        }
        String previousName = matchParticipantNames.put(gameState.playerId(), player.getName());
        if (gameState.role().faction() == Faction.IMPOSTOR && !player.getName().equals(previousName)) {
            refreshImpostorScoreboards(gameState.playerId());
        }
        if (config.worldBorderEnabled() && (!gameState.isDead() || config.worldBorderShowDead())) {
            PlayerWorldBorder.show(player, map.region(), config.worldBorderWarningDistance());
        }
        if (nametagHider != null) {
            nametagHider.hide(player);
        }
        vision.onReconnect(player, gameState);
        corpses.showTo(this, player);
        if (taskManager != null) {
            taskManager.onPlayerJoin(player, gameState);
        }
        ventManager.onReconnect(gameState);
        cameraManager.onReconnect(player);
        sabotage.onPlayerReconnect(player);
        send(player, messages.chat("chat.reconnected"));
        guardians.remind(player, gameState);
    }

    // ==================================================================================
    // 广播
    // ==================================================================================

    public void broadcast(Component component) {
        for (UUID id : queuedPlayers()) {
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.isOnline()) {
                send(player, component);
            }
        }
    }

    /**
     * 只发给排队中的其他玩家，用于“谁加入了排队”的通知。
     */
    private void broadcastQueueExcept(UUID exceptId, Component component) {
        for (UUID id : queuedPlayers()) {
            if (id.equals(exceptId)) {
                continue;
            }
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.isOnline()) {
                send(player, component);
            }
        }
    }

    public void broadcastParticipants(Component component) {
        for (PlayerGameState gameState : participants.values()) {
            Player player = gameState.player();
            if (player != null) {
                send(player, component);
            }
        }
    }

    public void send(Player player, Component component) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (scheduler.isFolia()) {
            scheduler.runAtEntity(player, () -> {
                if (player.isOnline()) {
                    player.sendMessage(component);
                }
            });
        } else {
            player.sendMessage(component);
        }
    }

    public void setState(GameState next) {
        state.set(next);
    }

    private String plainMapName() {
        return Text.plain(map.displayName());
    }

    // ==================================================================================
    // 对局数据记录
    // ==================================================================================

    private MatchRepository matchRepository() {
        Amongus owner = plugin instanceof Amongus amongus ? amongus : null;
        return owner == null ? null : owner.matchRepository();
    }

    private void recordMatchStart() {
        MatchRepository repository = matchRepository();
        List<MatchRepository.Participant> list = new ArrayList<>();
        for (PlayerGameState state : participants.values()) {
            Player player = state.player();
            String name = player == null ? "?" : player.getName();
            matchParticipantNames.put(state.playerId(), name);
            list.add(new MatchRepository.Participant(state.playerId(), name,
                    state.role().id(), state.role().faction().name(), 0));
        }
        if (repository == null) {
            return;
        }
        matchRecordFuture = repository.startMatch(map.id(), plainMapName(),
                System.currentTimeMillis(), list);
        matchRecordFuture.exceptionally(error -> {
            repository.logFailure("startMatch", error);
            return null;
        });
    }

    private void recordInventorySnapshot(Player player, PlayerGameState state, PlayerSnapshot snapshot) {
        CompletableFuture<Long> future = matchRecordFuture;
        MatchRepository repository = matchRepository();
        if (!(plugin instanceof Amongus)) {
            return;
        }
        if (future == null || repository == null) {
            throw new IllegalStateException("无法保存进局前的背包");
        }
        PlayerSnapshot.PersistentInventory data = snapshot.persistentInventory();
        String name = player.getName();
        UUID uuid = state.playerId();
        CompletableFuture<Void> persistence = future.thenCompose(matchId ->
                repository.saveEntryInventorySnapshot(matchId, uuid, name, data));
        try {
            // 保持玩家实体线程上的快照与清空为同一次操作，并限制等待数据库提交的时间。
            persistence.get(2, TimeUnit.SECONDS);
        } catch (ExecutionException error) {
            discardUnusedInventory(state, repository, future, persistence, uuid);
            throw new IllegalStateException("保存进局前的背包失败 " + name, error.getCause());
        } catch (InterruptedException | TimeoutException error) {
            discardUnusedInventory(state, repository, future, persistence, uuid);
            if (error instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("保存进局前的背包未及时完成 " + name, error);
        }
    }

    private void discardUnusedInventory(PlayerGameState state, MatchRepository repository,
                                        CompletableFuture<Long> match, CompletableFuture<Void> persistence, UUID player) {
        // 提交可能成功但响应丢失。等写入退出后，仅删除本局未用于清空背包的快照。
        state.setInventoryPersistence(persistence.handle((ignored, failure) -> null)
                .thenCompose(ignored -> match.thenCompose(id -> repository.discardUnusedInventory(id, player))));
    }

    private PlayerStateResetter inventoryRecovery() {
        return plugin instanceof Amongus owner ? owner.playerStateResetter() : null;
    }

    private void restoreOnlineInventory(Player player, PlayerSnapshot snapshot, CompletableFuture<Long> recordFuture,
                                        Runnable afterReturn) {
        PlayerStateResetter recovery = inventoryRecovery();
        boolean restoreStarted = false;
        try {
            if (!player.isOnline() || (recovery != null && !recovery.canApplyPrimaryRestore(player))) {
                if (recovery != null) {
                    recovery.releaseOnlineRestore(player);
                }
                return;
            }
            snapshot.restore(player, scheduler, afterReturn);
            restoreStarted = true;
            if (recovery != null) {
                recovery.completeOnlineRestore(player, recordFuture);
            }
        } catch (RuntimeException error) {
            if (recovery != null) {
                recovery.releaseOnlineRestore(player);
            }
            plugin.getLogger().log(Level.WARNING, "[MatchDB] 在线背包仍待恢复 " + player.getUniqueId(), error);
        } finally {
            if (!restoreStarted) {
                afterReturn.run();
            }
        }
    }

    private void recordPlayerLeft(PlayerGameState state) {
        recordPlayerLeft(state, false);
    }

    private void recordPlayerLeft(PlayerGameState state, boolean forceOffline) {
        CompletableFuture<Long> future = matchRecordFuture;
        MatchRepository repository = matchRepository();
        if (future == null || repository == null) {
            return;
        }
        UUID uuid = state.playerId();
        int done = taskManager == null ? 0 : taskManager.completedTasks(uuid);
        int total = taskManager == null ? 0 : taskManager.totalTasks(uuid);
        boolean dead = state.isDead();
        // 记录断开时保留原背包快照，等待结算恢复。
        future.thenAccept(matchId -> repository.markLeft(matchId, uuid, dead, done, total, false));
    }

    private void recordPlayerReconnected(UUID playerId) {
        CompletableFuture<Long> future = matchRecordFuture;
        MatchRepository repository = matchRepository();
        if (future == null || repository == null || playerId == null) {
            return;
        }
        future.thenAccept(matchId -> repository.markOnline(matchId, playerId));
    }

    private void recordMatchFinish(List<PlayerGameState> states) {
        CompletableFuture<Long> future = matchRecordFuture;
        matchRecordFuture = null;
        MatchRepository repository = matchRepository();
        if (future == null || repository == null) {
            matchParticipantNames.clear();
            matchWinner = null;
            matchEndReason = null;
            return;
        }
        String winner = matchWinner;
        String reason = matchEndReason == null || matchEndReason.isBlank() ? "force-end" : matchEndReason;
        List<MatchRepository.PlayerResult> results = new ArrayList<>();
        for (PlayerGameState state : states) {
            UUID uuid = state.playerId();
            Player player = state.player();
            String name = player == null
                    ? matchParticipantNames.getOrDefault(uuid, "?")
                    : player.getName();
            int done = taskManager == null ? 0 : taskManager.completedTasks(uuid);
            int total = taskManager == null ? 0 : taskManager.totalTasks(uuid);
            // 背包必须保存成功后才会标记为已恢复。
            results.add(new MatchRepository.PlayerResult(uuid, name, state.isDead(),
                    player != null && player.isOnline(), done, total,
                    matchResultFor(winner, state.role().faction()), false));
        }
        long endedAt = System.currentTimeMillis();
        CompletableFuture<?>[] snapshots = states.stream().map(PlayerGameState::inventoryPersistence)
                .toArray(CompletableFuture<?>[]::new);
        PlayerStateResetter recovery = inventoryRecovery();
        future.thenCompose(matchId -> CompletableFuture.allOf(snapshots)
                        .thenCompose(ignored -> repository.finishMatchEventually(matchId, endedAt, winner, reason, results))
                        .thenRun(() -> {
                            if (recovery != null) {
                                recovery.recoverFinishedMatch(matchId);
                            }
                        }))
                .exceptionally(error -> {
                    repository.logFailure("finishMatch", error);
                    return null;
                });
        matchParticipantNames.clear();
        matchWinner = null;
        matchEndReason = null;
    }

    private static String matchResultFor(String winner, Faction faction) {
        if (winner == null) {
            return "ABORTED";
        }
        if (winner.contains("crew") || winner.contains("tasks")) {
            return faction == Faction.CREWMATE ? "WIN" : "LOSE";
        }
        if (winner.contains("impostor")) {
            return faction == Faction.IMPOSTOR ? "WIN" : "LOSE";
        }
        return "ABORTED";
    }

    private static final class QuitGrace {
        private final long deadline;
        private final PlayerSnapshot inventory;
        private final int heldSlot;
        private final Location cameraOrigin;
        private volatile TaskHandle task;

        private QuitGrace(long deadline, PlayerSnapshot inventory, int heldSlot, Location cameraOrigin) {
            this.deadline = deadline;
            this.inventory = inventory;
            this.heldSlot = heldSlot;
            this.cameraOrigin = cameraOrigin;
        }

        private void cancel() {
            TaskHandle handle = task;
            if (handle != null) {
                handle.cancel();
            }
        }
    }

    private static final class HostVote {
        private final UUID initiator;
        private final UUID target;
        private final UUID originalHost;
        private final Set<UUID> yes = ConcurrentHashMap.newKeySet();
        private final Set<UUID> no = ConcurrentHashMap.newKeySet();

        private HostVote(UUID initiator, UUID target, UUID originalHost) {
            this.initiator = initiator;
            this.target = target;
            this.originalHost = originalHost;
        }
    }
}
