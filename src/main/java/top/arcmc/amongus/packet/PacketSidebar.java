package top.arcmc.amongus.packet;

import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.score.FixedScoreFormat;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisplayScoreboard;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective.ObjectiveMode;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective.RenderType;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateScore;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateScore.Action;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 纯发包侧边栏（不使用 Bukkit Scoreboard，避免与其他插件冲突）。
 */
public final class PacketSidebar {

    private final String objectiveName;
    private final Map<UUID, List<Line>> rendered = new ConcurrentHashMap<>();

    public PacketSidebar(String objectiveName) {
        this.objectiveName = objectiveName;
    }

    public void create(Player player, Component title) {
        User user = PacketSender.userOf(player);
        if (user == null) {
            return;
        }
        PacketSender.send(user, new WrapperPlayServerScoreboardObjective(
                objectiveName, ObjectiveMode.REMOVE, title, RenderType.INTEGER));
        PacketSender.send(user, new WrapperPlayServerScoreboardObjective(
                objectiveName, ObjectiveMode.CREATE, title, RenderType.INTEGER,
                new FixedScoreFormat(Component.empty())));
        PacketSender.send(user, new WrapperPlayServerDisplayScoreboard(1, objectiveName));
    }

    public void update(Player player, Component title, List<Line> lines) {
        User user = PacketSender.userOf(player);
        if (user == null) {
            return;
        }
        List<Line> current = rendered.computeIfAbsent(player.getUniqueId(), ignored -> new ArrayList<>());
        for (Line line : current) {
            PacketSender.send(user, new WrapperPlayServerUpdateScore(
                    line.key(), Action.REMOVE_ITEM, objectiveName, Optional.empty()));
        }
        for (Line line : lines) {
            PacketSender.send(user, new WrapperPlayServerUpdateScore(
                    line.key(), Action.CREATE_OR_UPDATE_ITEM, objectiveName,
                    line.score(), line.displayName(),
                    new FixedScoreFormat(Component.text(line.scoreText(), line.scoreColor()))));
        }
        current.clear();
        current.addAll(lines);
    }

    public void rebuild(Player player, Component title, List<Line> lines) {
        rendered.remove(player.getUniqueId());
        create(player, title);
        update(player, title, lines);
    }

    public void remove(Player player) {
        User user = PacketSender.userOf(player);
        if (user != null) {
            PacketSender.send(user, new WrapperPlayServerScoreboardObjective(
                    objectiveName, ObjectiveMode.REMOVE, Component.empty(), RenderType.INTEGER));
        }
        rendered.remove(player.getUniqueId());
    }

    public void forget() {
        rendered.clear();
    }

    public record Line(String key, Component displayName, int score,
                       String scoreText, NamedTextColor scoreColor) {
    }
}
