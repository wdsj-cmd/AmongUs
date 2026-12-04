package top.arcmc.amongus.game;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.CollisionRule;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.NameTagVisibility;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.OptionData;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.ScoreBoardTeamInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams.TeamMode;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import top.arcmc.amongus.packet.PacketSender;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 对局内隐藏玩家名字牌（包括隔墙可见的名字）。
 *
 * 使用两层：
 * 1. 客户端队伍 NAME_TAG_VISIBILITY=NEVER；Paper 另同步 Bukkit 记分板，Folia 只发包；
 * 2. 直接拦截出站队伍包，把发给对局玩家的所有队伍名字牌可见性强制改成 NEVER，
 *    避免 TAB 等队伍管理插件把它改回可见。
 */
public final class NametagHider implements PacketListener {

    private static final String TEAM_NAME = "amongus_nametags";

    private final SchedulerAdapter scheduler;
    private final Set<String> hidden = ConcurrentHashMap.newKeySet();
    // 记录服务器发出的原始队伍信息，隐藏/恢复时用来重建队伍包。
    private final Map<String, ScoreBoardTeamInfo> teamCache = new ConcurrentHashMap<>();
    // 周期性直接向客户端重发“隐藏名字牌”队伍，避免任何插件在两次发包之间覆盖可见性。
    private volatile TaskHandle broadcastTask;

    public NametagHider(SchedulerAdapter scheduler) {
        this.scheduler = scheduler;
    }

    // ==================================================================================
    // 出站队伍包拦截
    // ==================================================================================

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.getPacketType() != PacketType.Play.Server.TEAMS) {
            return;
        }
        WrapperPlayServerTeams teams = new WrapperPlayServerTeams(event);
        TeamMode mode = teams.getTeamMode();
        String teamName = teams.getTeamName();
        if (mode == TeamMode.REMOVE) {
            teamCache.remove(teamName);
            return;
        }
        Optional<ScoreBoardTeamInfo> infoOptional = teams.getTeamInfo();
        if (infoOptional.isPresent()) {
            ScoreBoardTeamInfo info = infoOptional.get();
            teamCache.put(teamName, copy(info, info.getTagVisibility()));
        }
        User user = event.getUser();
        if (user == null) {
            return;
        }
        Player viewer = Bukkit.getPlayer(user.getUUID());
        if (viewer == null || !hidden.contains(viewer.getName()) || infoOptional.isEmpty()) {
            return;
        }
        // 对局内玩家收到的所有队伍创建/更新包，名字牌可见性一律改为 NEVER。
        ScoreBoardTeamInfo forced = copy(infoOptional.get(), NameTagVisibility.NEVER);
        event.setCancelled(true);
        user.sendPacketSilently(new WrapperPlayServerTeams(
                teamName, mode, forced, teams.getPlayers()));
    }

    private static ScoreBoardTeamInfo copy(ScoreBoardTeamInfo info, NameTagVisibility visibility) {
        return new ScoreBoardTeamInfo(
                info.getDisplayName(),
                info.getPrefix(),
                info.getSuffix(),
                visibility,
                info.getCollisionRule(),
                info.getColor(),
                info.getOptionData());
    }

    // ==================================================================================
    // 隐藏 / 恢复
    // ==================================================================================

    public void hide(Player player) {
        if (player != null) {
            hide(List.of(player.getName()));
        }
    }

    public void hide(Collection<String> names) {
        if (names == null || names.isEmpty()) {
            return;
        }
        List<String> copy = new ArrayList<>(names);
        scheduler.runGlobal(() -> {
            // Folia does not support scoreboard team mutations; an exception here would prevent all packets.
            Team team = null;
            if (!scheduler.isFolia()) {
                Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
                team = board.getTeam(TEAM_NAME);
                if (team == null) {
                    team = board.registerNewTeam(TEAM_NAME);
                }
                team.setOption(Team.Option.NAME_TAG_VISIBILITY, Team.OptionStatus.NEVER);
            }
            for (String name : copy) {
                if (name == null || name.isBlank()) {
                    continue;
                }
                if (team != null) {
                    team.addEntry(name);
                }
                hidden.add(name);
                Player player = Bukkit.getPlayerExact(name);
                if (player != null) {
                    // 立刻对客户端已有的队伍补一条 UPDATE，避免等下一个队伍包。
                    sendCachedUpdates(player, NameTagVisibility.NEVER);
                }
            }
            // 同时写进每个查看者当前使用的记分板（AzuraBoard 等可能给玩家换了独立记分板）。
            applyToViewerBoards(hidden, true);
            // 直接重新下发 NEVER 队伍，并周期性保持，防止 TAB 等插件在中间覆盖。
            broadcastTeam();
            ensureBroadcastTask();
        });
    }

    public void show(Player player) {
        if (player != null) {
            show(List.of(player.getName()));
        }
    }

    public void show(Collection<String> names) {
        if (names == null || names.isEmpty()) {
            return;
        }
        List<String> copy = new ArrayList<>(names);
        scheduler.runGlobal(() -> {
            Team team = null;
            if (!scheduler.isFolia()) {
                team = Bukkit.getScoreboardManager().getMainScoreboard().getTeam(TEAM_NAME);
            }
            for (String name : copy) {
                if (name == null || name.isBlank()) {
                    continue;
                }
                if (team != null) {
                    team.removeEntry(name);
                }
                hidden.remove(name);
                Player player = Bukkit.getPlayerExact(name);
                if (player != null) {
                    sendCachedUpdates(player, null);
                }
            }
            applyToViewerBoards(copy, false);
            if (team != null && team.getEntries().isEmpty() && hidden.isEmpty()) {
                team.unregister();
            }
            if (hidden.isEmpty()) {
                stopBroadcastTask();
                sendRemoveTeamToAll();
            } else {
                // 还有其他人需要隐藏，重新写一遍剩余成员，避免刚移除的成员影响队伍。
                applyToViewerBoards(hidden, true);
                broadcastTeam();
            }
        });
    }

    /**
     * 插件禁用/异常兜底：移除所有隐藏设置。
     */
    public void showAll() {
        scheduler.runGlobal(() -> {
            if (!scheduler.isFolia()) {
                Team team = Bukkit.getScoreboardManager().getMainScoreboard().getTeam(TEAM_NAME);
                if (team != null) {
                    team.unregister();
                }
            }
            for (String name : new ArrayList<>(hidden)) {
                Player player = Bukkit.getPlayerExact(name);
                if (player != null) {
                    sendCachedUpdates(player, null);
                }
            }
            applyToViewerBoards(hidden, false);
            hidden.clear();
            stopBroadcastTask();
            sendRemoveTeamToAll();
        });
    }

    /**
     * 把隐藏成员写进每个在线玩家“当前使用”的记分板。
     *
     * 某些计分板插件（如 AzuraBoard）会给玩家设置独立 scoreboard，
     * 只改主记分板时客户端根本收不到队伍包。
     */
    private void applyToViewerBoards(Collection<String> members, boolean hide) {
        if (scheduler.isFolia() || members == null || members.isEmpty()) {
            return;
        }
        List<String> copy = new ArrayList<>(members);
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            Scoreboard board = viewer.getScoreboard();
            if (board == null) {
                continue;
            }
            Team team = board.getTeam(TEAM_NAME);
            if (hide) {
                if (team == null) {
                    team = board.registerNewTeam(TEAM_NAME);
                }
                team.setOption(Team.Option.NAME_TAG_VISIBILITY, Team.OptionStatus.NEVER);
                for (String name : copy) {
                    if (name != null && !name.isBlank()) {
                        team.addEntry(name);
                    }
                }
            } else if (team != null) {
                for (String name : copy) {
                    if (name != null) {
                        team.removeEntry(name);
                    }
                }
                if (team.getEntries().isEmpty()) {
                    team.unregister();
                }
            }
        }
    }

    private void ensureBroadcastTask() {
        if (broadcastTask != null) {
            return;
        }
        // 0.25 秒刷新一次，减少被其他计分板/队伍插件覆盖的窗口。
        broadcastTask = scheduler.runGlobalTimer(this::broadcastTeam, 20L, 5L);
    }

    /**
     * 立即重新下发一次隐藏队伍（会议开始等关键节点调用）。
     */
    public void refresh() {
        scheduler.runGlobal(this::broadcastTeam);
    }

    private void stopBroadcastTask() {
        TaskHandle handle = broadcastTask;
        broadcastTask = null;
        if (handle != null) {
            handle.cancel();
        }
    }

    /**
     * 直接向所有在线客户端下发/刷新 NEVER 队伍。
     * 即使 TAB 或其他队伍插件把名字牌改回可见，也会在 0.5 秒内重新隐藏。
     */
    private void broadcastTeam() {
        List<String> members = new ArrayList<>(hidden);
        if (members.isEmpty()) {
            stopBroadcastTask();
            sendRemoveTeamToAll();
            return;
        }
        // 每次广播前也重新写入各玩家当前记分板，防止被计分板插件重置。
        applyToViewerBoards(members, true);
        ScoreBoardTeamInfo info = new ScoreBoardTeamInfo(
                Component.empty(), Component.empty(), Component.empty(),
                NameTagVisibility.NEVER, CollisionRule.ALWAYS,
                NamedTextColor.WHITE, OptionData.NONE);
        for (Player player : Bukkit.getOnlinePlayers()) {
            User user = PacketSender.userOf(player);
            if (user == null) {
                continue;
            }
            user.sendPacketSilently(new WrapperPlayServerTeams(
                    TEAM_NAME, TeamMode.CREATE, info, members));
        }
    }

    private void sendRemoveTeamToAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            User user = PacketSender.userOf(player);
            if (user == null) {
                continue;
            }
            user.sendPacketSilently(new WrapperPlayServerTeams(
                    TEAM_NAME, TeamMode.REMOVE, Optional.empty(), List.of()));
        }
    }

    /**
     * 用缓存的原始队伍信息给玩家补发队伍 UPDATE。
     * visibility 为 null 表示恢复服务器原来的可见性。
     */
    private void sendCachedUpdates(Player viewer, NameTagVisibility visibility) {
        User user = PacketSender.userOf(viewer);
        if (user == null) {
            return;
        }
        for (Map.Entry<String, ScoreBoardTeamInfo> entry : teamCache.entrySet()) {
            NameTagVisibility target = visibility == null
                    ? entry.getValue().getTagVisibility() : visibility;
            ScoreBoardTeamInfo info = copy(entry.getValue(), target);
            user.sendPacketSilently(new WrapperPlayServerTeams(
                    entry.getKey(), TeamMode.UPDATE, info, List.of()));
        }
    }
}
