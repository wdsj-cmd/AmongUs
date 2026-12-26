package top.arcmc.amongus.game;

import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.gui.VoteGui;
import top.arcmc.amongus.packet.CorpseManager;
import top.arcmc.amongus.packet.PacketEffects;
import top.arcmc.amongus.packet.PlayerVisibility;
import top.arcmc.amongus.packet.PlayerWorldBorder;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;
import top.arcmc.amongus.util.Text;
import top.arcmc.amongus.util.PlayerColors;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 会议管理（每局一个实例）。
 *
 * 会议流程：
 * 1. 存活玩家传送回各自入场点并冻结；
 * 2. 打开投票 GUI；
 * 3. 计时结束统计票数，最多者放逐，平票/跳过/无人投票则无人出局；
 * 4. 解除冻结、重置冷却、检查胜负。
 */
public final class MeetingManager {

    public enum MeetingReason {
        REPORT,
        EMERGENCY
    }

    private static final UUID SKIP = new UUID(0L, 0L);

    private final GameRoom room;
    private final JavaPlugin plugin;
    private final Messages messages;
    private final SchedulerAdapter scheduler;
    private final PluginConfig config;
    private final CorpseManager corpses;
    private final FreezeController freeze;
    private final PlayerVisibility visibility;
    private final VoteGui voteGui;

    private final Map<UUID, UUID> votes = new ConcurrentHashMap<>();
    private final Map<Integer, UUID> candidateSlots = new ConcurrentHashMap<>();
    private final List<UUID> candidates = new CopyOnWriteArrayList<>();
    private final Set<UUID> voters = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean tallying = new AtomicBoolean(false);

    private volatile boolean active;
    private volatile long endsAt;
    private volatile TaskHandle timer;

    public MeetingManager(GameRoom room, JavaPlugin plugin, Messages messages, SchedulerAdapter scheduler,
                          PluginConfig config, CorpseManager corpses, FreezeController freeze,
                          PlayerVisibility visibility) {
        this.room = room;
        this.plugin = plugin;
        this.messages = messages;
        this.scheduler = scheduler;
        this.config = config;
        this.corpses = corpses;
        this.freeze = freeze;
        this.visibility = visibility;
        this.voteGui = new VoteGui(messages, scheduler);
    }

    public boolean isActive() {
        return active;
    }

    public Map<Integer, UUID> candidateSlots() {
        return Map.copyOf(candidateSlots);
    }

    public int votesFor(UUID target) {
        int count = 0;
        for (UUID vote : votes.values()) {
            if (target.equals(vote)) {
                count++;
            }
        }
        return count;
    }

    public int skipVotes() {
        int count = 0;
        for (UUID vote : votes.values()) {
            if (SKIP.equals(vote)) {
                count++;
            }
        }
        return count;
    }


    /**
     * 开始会议。调用前必须处于 PLAYING。
     */
    public boolean start(MeetingReason reason, Player reporter) {
        return start(reason, reporter, null);
    }

    public boolean start(MeetingReason reason, Player reporter, String corpseOwnerName) {
        boolean emergency = reason == MeetingReason.EMERGENCY;
        var result = room.beginMeeting(emergency, reporter == null ? null : reporter.getUniqueId());
        if (result != GameRoom.MeetingStartResult.STARTED) {
            if (reporter != null) {
                String message = switch (result) {
                    case SABOTAGE -> "sabotage.meeting-blocked";
                    case DISABLED -> "meeting.emergency-disabled";
                    case LIMIT_REACHED -> "meeting.emergency-limit-reached";
                    default -> "meeting.not-now";
                };
                room.send(reporter, messages.chat(message));
            }
            return false;
        }
        // Snapshot physical bodies/vents before cameras or meeting teleports move the players.
        room.cameraManager().rememberMeetingPositions();
        // 会议开始：所有在管道里的伪装者强制退出并恢复可见。
        room.ventManager().exitAll(false);
        room.ventManager().clearHighlights();
        // 会议桌旁所有存活玩家互相可见，并重新下发名字牌隐藏。
        room.visionController().onMeetingStart();
        room.refreshNametags();
        tallying.set(false);
        votes.clear();
        candidateSlots.clear();
        candidates.clear();
        voters.clear();

        for (PlayerGameState state : room.participantStates()) {
            if (state.isDead() || state.player() == null) {
                continue;
            }
            candidates.add(state.playerId());
            voters.add(state.playerId());
        }
        candidates.sort(Comparator.comparing(id -> {
            Player player = Bukkit.getPlayer(id);
            return player == null ? "?" : player.getName();
        }));
        int slot = 0;
        for (UUID id : candidates) {
            if (slot >= 45) {
                break;
            }
            candidateSlots.put(slot++, id);
        }

        endsAt = System.currentTimeMillis() + room.activeSettings().meetingDuration() * 1000L;
        active = true;
        String key = reason == MeetingReason.REPORT
                ? (corpseOwnerName == null || corpseOwnerName.isBlank()
                        ? "meeting.started-report-unknown" : "meeting.started-report")
                : "meeting.started-emergency";
        room.broadcastParticipants(messages.chat(key,
                "player", reporter == null ? "?" : reporter.getName(),
                "victim", corpseOwnerName == null || corpseOwnerName.isBlank() ? "?" : corpseOwnerName));
        if (room.activeSettings().publicVoteTargets()) {
            room.broadcastParticipants(messages.chat("meeting.vote-targets-public"));
        }
        // 存活玩家仍有石头按钮，提示可随时重新打开投票界面。
        for (UUID voterId : voters) {
            Player voter = Bukkit.getPlayer(voterId);
            if (voter != null) {
                room.send(voter, messages.chat("meeting.button-hint"));
            }
        }
        // 尸体在会议开始时会被统一清理，先统计场上未报告的尸体：
        // 主动会议公布全部；报告会议公布除被报告者以外的其他尸体。
        List<String> unreported = new ArrayList<>();
        for (CorpseManager.Corpse corpse : corpses.corpsesOf(room)) {
            String name = corpse.ownerName();
            if (name == null || name.isBlank()) {
                continue;
            }
            if (reason == MeetingReason.REPORT && corpseOwnerName != null
                    && name.equalsIgnoreCase(corpseOwnerName)) {
                continue;
            }
            if (!unreported.contains(name)) {
                unreported.add(name);
            }
        }
        if (!unreported.isEmpty()) {
            unreported.sort(String.CASE_INSENSITIVE_ORDER);
            String corpseKey = reason == MeetingReason.REPORT
                    ? "meeting.other-corpses" : "meeting.emergency-corpses";
            room.broadcastParticipants(messages.chat(corpseKey,
                    "count", String.valueOf(unreported.size()),
                    "victims", String.join("、", unreported)));
        }

        plugin.getLogger().info("[Meeting] 开始 reason=" + reason
                + " reporter=" + (reporter == null ? "?" : reporter.getName())
                + (reason == MeetingReason.REPORT ? " victim=" + corpseOwnerName : "")
                + " candidates=" + candidates.size()
                + " duration=" + room.activeSettings().meetingDuration() + "s");

        corpses.destroyAll(room);
        if (room.taskManager() != null) {
            room.taskManager().onMeetingStart();
        }

        Sound startSound = config.meetingStartSound();
        for (PlayerGameState state : room.participantStates()) {
            Player player = state.player();
            if (player == null) {
                continue;
            }
            scheduler.runAtEntity(player, () -> {
                if (!player.isOnline() || room.state() != GameState.MEETING
                        || room.participant(state.playerId()) != state) {
                    return;
                }
                if (startSound.volume() > 0) {
                    player.playSound(startSound, Sound.Emitter.self());
                }
                if (state.isDead()) {
                    player.closeInventory();
                    player.getInventory().setHeldItemSlot(GameRoom.EMPTY_HAND_SLOT);
                } else {
                    room.cameraManager().stopForTransition(player, () -> beginForAlive(player, state));
                }
            });
        }

        timer = scheduler.runGlobalTimer(this::tick, 20L, 20L);
        if (room.state() != GameState.MEETING) {
            abort();
            return false;
        }
        return true;
    }

    private void beginForAlive(Player player, PlayerGameState state) {
        if (!player.isOnline() || room.state() != GameState.MEETING) {
            return;
        }
        var world = room.map().world();
        if (world == null) {
            return;
        }
        player.closeInventory();
        // 会议开始时统一空手，避免伪装者手持击杀骨头。
        player.getInventory().setHeldItemSlot(GameRoom.EMPTY_HAND_SLOT);
        freeze.freeze(player, player.getLocation());
        Location entrance = state.entrance().toLocation(world);
        freeze.teleport(player, entrance, success -> scheduler.runAtEntity(player, () -> {
            if (!player.isOnline() || state.isOffline() || room.state() != GameState.MEETING) {
                return;
            }
            freeze.freeze(player, entrance);
            if (config.worldBorderEnabled()) {
                PlayerWorldBorder.show(player, room.map().region(), config.worldBorderWarningDistance());
            }
            // 传送完成后打开投票 GUI
            scheduler.runAtEntityLater(player, () -> {
                UUID playerId = player.getUniqueId();
                if (player.isOnline() && active && voters.contains(playerId) && !votes.containsKey(playerId)) {
                    voteGui.open(player, this);
                }
            }, 5L);
        }));
    }

    private void tick() {
        if (!active || room.state() != GameState.MEETING) {
            cancelTimer();
            return;
        }
        long remainingMillis = endsAt - System.currentTimeMillis();
        int seconds = (int) Math.ceil(remainingMillis / 1000.0D);
        if (seconds <= 0) {
            tally();
            return;
        }
        for (PlayerGameState state : room.participantStates()) {
            Player player = state.player();
            if (player != null) {
                scheduler.runAtEntity(player, () -> player.sendActionBar(
                        messages.component("meeting.countdown", "seconds", String.valueOf(seconds))));
            }
        }
    }

    public void openVoteGui(Player player) {
        if (!active) {
            room.send(player, messages.chat("meeting.not-now"));
            return;
        }
        if (!voters.contains(player.getUniqueId())) {
            room.send(player, messages.chat("meeting.not-voter"));
            return;
        }
        if (votes.containsKey(player.getUniqueId())) {
            room.send(player, messages.chat("meeting.vote-locked"));
            return;
        }
        voteGui.open(player, this);
    }

    public boolean castVote(Player voter, UUID target, boolean skip) {
        synchronized (votes) {
            if (!active || room.state() != GameState.MEETING) {
                room.send(voter, messages.chat("meeting.not-now"));
                return false;
            }
            if (voter == null || !voters.contains(voter.getUniqueId())) {
                room.send(voter, messages.chat("meeting.not-voter"));
                return false;
            }
            UUID voterId = voter.getUniqueId();
            if (votes.containsKey(voterId)) {
                room.send(voter, messages.chat("meeting.vote-locked"));
                return false;
            }
            if (!skip && (target == null || !candidates.contains(target))) {
                room.send(voter, messages.chat("meeting.vote-invalid"));
                return false;
            }

            votes.put(voterId, skip ? SKIP : target);
            Player targetPlayer = skip ? null : Bukkit.getPlayer(target);
            String targetName = voteName(target, targetPlayer == null ? "?" : targetPlayer.getName());
            String voterName = voteName(voterId, voter.getName());
            room.send(voter, messages.chat(skip ? "meeting.voted-skip" : "meeting.voted", "target", targetName));

            boolean publicTargets = room.activeSettings().publicVoteTargets();
            int voted = votes.size();
            int total = voters.size();
            var progress = publicTargets && !skip
                    ? messages.chat("meeting.vote-progress-public",
                            "player", voterName, "target", targetName, "voted", voted, "total", total)
                    : messages.chat(publicTargets ? "meeting.vote-progress-public-skip" : "meeting.vote-progress",
                            "player", voterName, "voted", voted, "total", total);
            room.broadcastParticipants(progress);
        }
        // 投票后关闭 GUI，后续点击不会被接受。
        scheduler.runAtEntity(voter, voter::closeInventory);
        finishVotingIfComplete();
        return true;
    }

    public Component candidateColor(UUID playerId) {
        PlayerGameState participant = room.participant(playerId);
        return PlayerColors.label(participant == null ? -1 : participant.markerColor());
    }

    private String voteName(UUID playerId, String name) {
        PlayerGameState participant = playerId == null ? null : room.participant(playerId);
        return name + PlayerColors.markup(participant == null ? -1 : participant.markerColor());
    }

    /** 所有存活选民都已投票后立即结算，不再等待会议倒计时。 */
    private void finishVotingIfComplete() {
        if (active && !voters.isEmpty() && votes.size() >= voters.size()) {
            tally();
        }
    }

    public void handleVoteClick(Player player, int slot) {
        if (slot == VoteGui.SLOT_CLOSE) {
            player.closeInventory();
            return;
        }
        if (slot == VoteGui.SLOT_SKIP) {
            castVote(player, null, true);
            return;
        }
        UUID target = candidateSlots.get(slot);
        if (target != null) {
            castVote(player, target, false);
        }
    }

    private void tally() {
        Map<UUID, UUID> ballots;
        synchronized (votes) {
            if (!active || !tallying.compareAndSet(false, true)) {
                return;
            }
            active = false;
            ballots = Map.copyOf(votes);
        }
        cancelTimer();

        for (PlayerGameState state : room.participantStates()) {
            Player player = state.player();
            if (player != null) {
                scheduler.runAtEntity(player, player::closeInventory);
            }
        }

        Map<UUID, Integer> counts = new ConcurrentHashMap<>();
        int skipCount = 0;
        for (UUID vote : ballots.values()) {
            if (SKIP.equals(vote)) {
                skipCount++;
            } else {
                counts.merge(vote, 1, Integer::sum);
            }
        }

        room.broadcastParticipants(messages.chat("meeting.results-header"));
        for (Map.Entry<UUID, Integer> entry : counts.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            room.broadcastParticipants(messages.chat("meeting.result-count",
                    "player", player == null ? "?" : player.getName(),
                    "count", String.valueOf(entry.getValue())));
        }
        room.broadcastParticipants(messages.chat("meeting.result-skip-count",
                "count", String.valueOf(skipCount)));

        int max = skipCount;
        boolean tie = false;
        UUID winner = null;
        for (Map.Entry<UUID, Integer> entry : counts.entrySet()) {
            int count = entry.getValue();
            if (count > max) {
                max = count;
                winner = entry.getKey();
                tie = false;
            } else if (count == max && count > 0) {
                tie = true;
            }
        }
        plugin.getLogger().info("[Meeting] 统计 votes=" + votes.size()
                + " skip=" + skipCount
                + " counts=" + counts
                + " tie=" + tie
                + " winner=" + winner
                + " max=" + max);

        if (tie || max == 0) {
            room.broadcastParticipants(messages.chat(max == 0 ? "meeting.result-none" : "meeting.result-tie"));
        } else if (winner == null) {
            room.broadcastParticipants(messages.chat("meeting.result-skip"));
        } else {
            eject(winner);
        }

        room.broadcastParticipants(messages.chat("meeting.result-impostors-remaining",
                "count", room.aliveImpostorCount()));
        finishMeeting();
    }

    private void eject(UUID targetId) {
        PlayerGameState targetState = room.participant(targetId);
        if (targetState == null || targetState.isDead()) {
            room.broadcastParticipants(messages.chat("meeting.result-none"));
            return;
        }
        Player target = targetState.player();
        List<Player> aliveViewers = new ArrayList<>();
        for (PlayerGameState state : room.participantStates()) {
            if (state.isDead() || state.playerId().equals(targetId)) {
                continue;
            }
            Player viewer = state.player();
            if (viewer != null) {
                aliveViewers.add(viewer);
            }
        }
        targetState.setDead(true);
        room.guardians().assign(targetState);
        room.sabotage().onPlayerUnavailable(target);
        if (room.taskManager() != null) {
            room.taskManager().onPlayerDeath(targetState);
        }
        if (room.chatService() != null) {
            room.chatService().onPlayerEject(targetState);
        }

        if (target != null) {
            scheduler.runAtEntity(target, () -> room.cameraManager().returnToConsole(target, () -> {
                freeze.unfreeze(target);
                target.setGameMode(GameMode.SPECTATOR);
                target.setInvulnerable(true);
                target.getInventory().clear();
                target.closeInventory();
                PacketEffects.clear(target);
                if (config.worldBorderEnabled() && !config.worldBorderShowDead()) {
                    PlayerWorldBorder.reset(target);
                }
                target.sendMessage(messages.chat("meeting.ejected-victim"));
                room.guardians().remind(target, targetState);
            }));
            visibility.hideFrom(target, aliveViewers);
        }

        String name = target == null ? "?" : target.getName();
        room.broadcastParticipants(messages.chat("meeting.ejected",
                "player", name,
                "role", Text.plain(targetState.role().displayName())));
        plugin.getLogger().info("[Meeting] 放逐 " + name + " role=" + targetState.role().id());
    }

    private void finishMeeting() {
        if (!room.returnToPlaying()) {
            return;
        }

        for (PlayerGameState state : room.participantStates()) {
            Player player = state.player();
            if (player == null) {
                continue;
            }
            if (state.isDead()) {
                scheduler.runAtEntity(player, () -> room.cameraManager().returnToConsole(player, player::closeInventory));
            } else {
                scheduler.runAtEntity(player, () -> room.cameraManager().returnToConsole(player, () -> {
                    freeze.unfreeze(player);
                    room.refreshMeetingButton(player, state);
                    player.closeInventory();
                }));
            }
        }

        room.resetKillCooldown();
        room.resetMeetingCooldown();
        room.broadcastParticipants(messages.chat("meeting.ended"));
        if (room.taskManager() != null) {
            room.taskManager().onMeetingEnd();
        }
        room.ventManager().refreshAll();

        votes.clear();
        candidateSlots.clear();
        candidates.clear();
        voters.clear();
        plugin.getLogger().info("[Meeting] 结束 state=" + room.state().name()
                + " aliveImpostors=" + room.aliveImpostorCount()
                + " aliveCrew=" + room.aliveCrewCount());
        room.checkWin();
    }

    public void onPlayerReconnect(Player player, PlayerGameState state) {
        if (active && !tallying.get() && !state.isDead()) {
            beginForAlive(player, state);
        }
    }

    public void onQuit(UUID playerId) {
        synchronized (votes) {
            votes.remove(playerId);
            voters.remove(playerId);
            candidates.remove(playerId);
            candidateSlots.entrySet().removeIf(entry -> entry.getValue().equals(playerId));
        }
        // 剩余玩家都已投票时也允许提前结算。
        finishVotingIfComplete();
    }

    public void abort() {
        synchronized (votes) {
            active = false;
        }
        cancelTimer();
        for (PlayerGameState state : room.participantStates()) {
            Player player = state.player();
            if (player != null) {
                scheduler.runAtEntity(player, player::closeInventory);
            }
        }
        votes.clear();
        candidateSlots.clear();
        candidates.clear();
        voters.clear();
    }

    private void cancelTimer() {
        TaskHandle task = timer;
        timer = null;
        if (task != null) {
            task.cancel();
        }
    }
}
