package top.arcmc.amongus.game;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.scheduler.TaskHandle;
import top.arcmc.amongus.util.PlayerColors;
import top.arcmc.amongus.util.Text;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Match-only list labels; player APIs always run on that player's owning region. */
public final class MatchTabColors {
    private record Saved(Player player, Component base, Component applied, String marker) {}
    private final GameRoom room;
    private final SchedulerAdapter scheduler;
    private final Map<UUID, Saved> saved = new HashMap<>();
    private TaskHandle timer;
    private volatile boolean running;
    private long generation;

    MatchTabColors(GameRoom room, SchedulerAdapter scheduler) {
        this.room = room;
        this.scheduler = scheduler;
    }

    synchronized void start() {
        if (running) return;
        running = true;
        long epoch = ++generation;
        timer = scheduler.runGlobalTimer(() -> {
            if (!running || !room.state().isRunning()) return;
            for (PlayerGameState state : room.participantStates()) {
                Player player = state.player();
                if (player != null && !state.isOffline()) {
                    scheduler.runAtEntity(player, () -> refresh(player, state, epoch));
                }
            }
        }, 1L, 20L);
    }

    private synchronized void refresh(Player player, PlayerGameState state, long epoch) {
        if (!running || generation != epoch || !room.state().isRunning() || state.isOffline()
                || room.participant(state.playerId()) != state || Bukkit.getPlayer(state.playerId()) != player) return;
        Component current = player.playerListName();
        Saved previous = saved.get(state.playerId());
        Component base = current;
        if (previous != null && previous.player() == player) {
            base = java.util.Objects.equals(current, previous.applied()) ? previous.base() : strip(current, previous.marker());
        }
        Component colored = decorate(base, player.getName(), state.markerColor());
        saved.put(state.playerId(), new Saved(player, base, colored, marker(state.markerColor())));
        if (!java.util.Objects.equals(current, colored)) player.playerListName(colored);
    }

    public synchronized Component name(UUID id, Component original) {
        PlayerGameState state = room.participant(id);
        if (!running || !room.state().isRunning() || state == null || state.isOffline()) return original;
        Player player = state.player();
        return player == null ? original : decorate(original, player.getName(), state.markerColor());
    }

    private static Component decorate(Component original, String name, int rgb) {
        if (rgb < 0) return original;
        Component base = original == null ? Component.text(name) : original;
        String suffix = marker(rgb);
        String plain = Text.plain(base);
        if (plain.indexOf(suffix) == plain.length() - suffix.length() && plain.endsWith(suffix)) return base;
        // A single text component lets replaceText remove the exact marker even when
        // another plugin wraps our existing name with its own prefix/suffix.
        return strip(base, suffix).append(Component.text(suffix, net.kyori.adventure.text.format.TextColor.color(rgb)));
    }

    private static String marker(int rgb) {
        return rgb < 0 ? "" : " [" + PlayerColors.name(rgb) + "]";
    }

    private static Component strip(Component current, String marker) {
        return current == null || marker.isEmpty() ? current
                : current.replaceText(config -> config.matchLiteral(marker).replacement(Component.empty()));
    }

    synchronized void forget(Player player) {
        Saved previous = saved.remove(player.getUniqueId());
        if (previous != null) restore(previous);
    }

    synchronized void stop() {
        running = false;
        generation++;
        if (timer != null) { timer.cancel(); timer = null; }
        var previous = java.util.List.copyOf(saved.values());
        saved.clear();
        for (Saved entry : previous) scheduler.runAtEntity(entry.player(), () -> restore(entry));
    }

    private static void restore(Saved entry) {
        Player player = entry.player();
        if (player.isOnline() && Bukkit.getPlayer(player.getUniqueId()) == player) {
            Component current = player.playerListName();
            Component base = java.util.Objects.equals(current, entry.applied()) ? entry.base() : strip(current, entry.marker());
            if (!java.util.Objects.equals(current, base)) player.playerListName(base);
        }
    }
}
