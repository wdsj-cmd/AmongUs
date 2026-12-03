package top.arcmc.amongus.storage;

import top.arcmc.amongus.game.PlayerSnapshot;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * 对局与参与者数据持久化。
 *
 * 中途退出、掉线、未重连的玩家都会保留在 match_players 中；
 * 每局结束时统一补齐结果，服务器启动时把未结束局标记为 CRASHED，
 * 方便未来做登录状态/对局记录比对。
 */
public final class MatchRepository {

    public record Participant(UUID uuid,
                              String name,
                              String role,
                              String faction,
                              int tasksTotal) {
    }

    public record PlayerResult(UUID uuid,
                               String name,
                               boolean dead,
                               boolean online,
                               int tasksDone,
                               int tasksTotal,
                               String result,
                               boolean restored) {
    }

    public record InventorySnapshot(long matchId,
                                    UUID uuid,
                                    String name,
                                    byte[] inventory,
                                    byte[] armor,
                                    byte[] offhand,
                                    byte[] cursor,
                                    String gameMode,
                                    String world,
                                    double x, double y, double z,
                                    float yaw, float pitch,
                                    boolean allowFlight,
                                    boolean flying,
                                    double health,
                                    int food,
                                    float saturation,
                                    float walkSpeed,
                                    float flySpeed,
                                    boolean gravity,
                                    boolean invulnerable,
                                    boolean inventorySavedOffline) {
    }

    // inventory_snapshots.restored: 0 待恢复，1 已完成，2 离线背包已保存，待上线恢复其它状态。
    private static final String PARTICIPANT_SNAPSHOTS = """
            FROM inventory_snapshots AS snapshot
            JOIN match_records AS record_row ON record_row.id = snapshot.match_id
            JOIN match_players AS participant ON participant.match_id = snapshot.match_id
                AND participant.uuid = snapshot.uuid
            """;

    private static final String COMPLETED_PARTICIPANT_SNAPSHOTS =
            PARTICIPANT_SNAPSHOTS + " WHERE record_row.status IN ('FINISHED', 'CRASHED') ";

    private static final String NEWEST_SNAPSHOT = """
            AND NOT EXISTS (
                SELECT 1 FROM inventory_snapshots AS newer
                JOIN match_records AS newer_match ON newer_match.id = newer.match_id
                JOIN match_players AS newer_participant ON newer_participant.match_id = newer.match_id
                    AND newer_participant.uuid = newer.uuid
                WHERE newer.uuid = snapshot.uuid
                  AND newer.match_id > snapshot.match_id
            )
            """;

    private final Database database;
    private final java.util.logging.Logger logger;

    public MatchRepository(Database database, java.util.logging.Logger logger) {
        this.database = database;
        this.logger = logger;
    }

    public CompletableFuture<Long> startMatch(String mapId, String mapName, long startedAt,
                                              List<Participant> participants) {
        return database.submit(() -> {
            Connection connection = database.connection();
            if (connection == null) {
                return 0L;
            }
            return inTransaction(connection, transaction -> insertMatch(transaction, mapId, mapName, startedAt, participants));
        });
    }

    private long insertMatch(Connection connection, String mapId, String mapName, long startedAt,
                             List<Participant> participants) throws SQLException {
        long matchId;
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO match_records(map_id, map_name, started_at, status, player_count) "
                        + "VALUES(?, ?, ?, 'RUNNING', ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, mapId);
            statement.setString(2, mapName);
            statement.setLong(3, startedAt);
            statement.setInt(4, participants.size());
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new SQLException("未取得新对局编号");
                }
                matchId = keys.getLong(1);
            }
        }
        long joinedAt = System.currentTimeMillis();
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO match_players(match_id, uuid, name, role, faction, joined_at) "
                        + "VALUES(?, ?, ?, ?, ?, ?)")) {
            for (Participant participant : participants) {
                statement.setLong(1, matchId);
                statement.setString(2, participant.uuid().toString());
                statement.setString(3, participant.name());
                statement.setString(4, participant.role());
                statement.setString(5, participant.faction());
                statement.setLong(6, joinedAt);
                statement.addBatch();
            }
            statement.executeBatch();
        }
        return matchId;
    }

    /**
     * 中途退出：保留记录，标记离线、离开时间与任务进度。
     */
    public CompletableFuture<Void> markLeft(long matchId, UUID uuid, boolean dead,
                                            int tasksDone, int tasksTotal, boolean restored) {
        if (matchId <= 0 || uuid == null) {
            return CompletableFuture.completedFuture(null);
        }
        return database.execute(() -> {
            if (database.connection() == null) {
                return;
            }
            try (PreparedStatement statement = database.connection().prepareStatement(
                    "UPDATE match_players SET online = 0, left_at = ?, dead = ?, "
                            + "tasks_done = ?, tasks_total = ?, restored = ? "
                            + "WHERE match_id = ? AND uuid = ?")) {
                statement.setLong(1, System.currentTimeMillis());
                statement.setBoolean(2, dead);
                statement.setInt(3, tasksDone);
                statement.setInt(4, tasksTotal);
                statement.setBoolean(5, restored);
                statement.setLong(6, matchId);
                statement.setString(7, uuid.toString());
                statement.executeUpdate();
            } catch (SQLException exception) {
                logFailure("markLeft", exception);
            }
        });
    }

    public CompletableFuture<Void> markOnline(long matchId, UUID uuid) {
        if (matchId <= 0 || uuid == null) {
            return CompletableFuture.completedFuture(null);
        }
        return database.execute(() -> {
            if (database.connection() == null) {
                return;
            }
            try (PreparedStatement statement = database.connection().prepareStatement(
                    "UPDATE match_players SET online = 1, left_at = NULL "
                            + "WHERE match_id = ? AND uuid = ?")) {
                statement.setLong(1, matchId);
                statement.setString(2, uuid.toString());
                statement.executeUpdate();
            } catch (SQLException exception) {
                logFailure("markOnline", exception);
            }
        });
    }

    public CompletableFuture<Void> saveInventorySnapshot(long matchId, UUID uuid, String name,
                                                          PlayerSnapshot.PersistentInventory data) {
        return saveInventorySnapshot(matchId, uuid, name, data, false);
    }

    public CompletableFuture<Void> saveEntryInventorySnapshot(long matchId, UUID uuid, String name,
                                                               PlayerSnapshot.PersistentInventory data) {
        return saveInventorySnapshot(matchId, uuid, name, data, true);
    }

    private CompletableFuture<Void> saveInventorySnapshot(long matchId, UUID uuid, String name,
                                                           PlayerSnapshot.PersistentInventory data,
                                                           boolean enteringMatch) {
        if (matchId <= 0 || uuid == null || data == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("无效的背包快照"));
        }
        return database.submit(() -> {
            Connection connection = requireConnection();
            if (enteringMatch) {
                // 包括刚离开房间但结算事务尚未提交的上一局。
                try (PreparedStatement previous = connection.prepareStatement("SELECT 1 " + PARTICIPANT_SNAPSHOTS
                        + " WHERE snapshot.uuid = ? AND snapshot.match_id <> ? AND snapshot.restored IN (0, 2) "
                        + NEWEST_SNAPSHOT)) {
                    previous.setString(1, uuid.toString());
                    previous.setLong(2, matchId);
                    try (ResultSet result = previous.executeQuery()) {
                        if (result.next()) {
                            throw new IllegalStateException("上一局背包或玩家状态仍待恢复 " + uuid);
                        }
                    }
                }
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO inventory_snapshots("
                            + "match_id, uuid, name, inventory, armor, offhand, `cursor`, game_mode, world, "
                            + "x, y, z, yaw, pitch, allow_flight, flying, health, food, saturation, "
                            + "walk_speed, fly_speed, gravity, invulnerable, created_at, restored"
                            + ") VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0) "
                            + (database.usingMySql() ? "ON DUPLICATE KEY UPDATE restored = inventory_snapshots.restored"
                                                      : "ON CONFLICT(match_id, uuid) DO NOTHING"))) {
                statement.setLong(1, matchId);
                statement.setString(2, uuid.toString());
                statement.setString(3, name == null ? "?" : name);
                statement.setBytes(4, data.inventory());
                statement.setBytes(5, data.armor());
                statement.setBytes(6, data.offhand());
                statement.setBytes(7, data.cursor());
                statement.setString(8, data.gameMode());
                statement.setString(9, data.world());
                statement.setDouble(10, data.x());
                statement.setDouble(11, data.y());
                statement.setDouble(12, data.z());
                statement.setFloat(13, data.yaw());
                statement.setFloat(14, data.pitch());
                statement.setBoolean(15, data.allowFlight());
                statement.setBoolean(16, data.flying());
                statement.setDouble(17, data.health());
                statement.setInt(18, data.food());
                statement.setFloat(19, data.saturation());
                statement.setFloat(20, data.walkSpeed());
                statement.setFloat(21, data.flySpeed());
                statement.setBoolean(22, data.gravity());
                statement.setBoolean(23, data.invulnerable());
                statement.setLong(24, System.currentTimeMillis());
                statement.executeUpdate();
            }
            return null;
        });
    }

    /**
     * 只恢复已结束对局中，该玩家最新且尚未完成的快照。
     */
    public CompletableFuture<InventorySnapshot> findPendingInventory(UUID uuid) {
        if (uuid == null) {
            return CompletableFuture.completedFuture(null);
        }
        return database.submit(() -> {
            try (PreparedStatement statement = requireConnection().prepareStatement(
                    "SELECT snapshot.* " + COMPLETED_PARTICIPANT_SNAPSHOTS
                            + " AND snapshot.uuid = ? AND snapshot.restored IN (0, 2) " + NEWEST_SNAPSHOT)) {
                statement.setString(1, uuid.toString());
                try (ResultSet result = statement.executeQuery()) {
                    return result.next() ? readInventorySnapshot(result, uuid) : null;
                }
            }
        });
    }

    /**
     * 找出仍需写入离线玩家数据的参与者。matchId 为 0 时检查所有已结束对局。
     */
    public CompletableFuture<List<UUID>> findPendingInventoryPlayers(long matchId) {
        return database.submit(() -> {
            String sql = "SELECT snapshot.uuid " + COMPLETED_PARTICIPANT_SNAPSHOTS
                    + " AND snapshot.restored = 0 " + NEWEST_SNAPSHOT;
            if (matchId != 0) {
                sql += " AND snapshot.match_id = ?";
            }
            try (PreparedStatement statement = requireConnection().prepareStatement(sql)) {
                if (matchId != 0) {
                    statement.setLong(1, matchId);
                }
                try (ResultSet result = statement.executeQuery()) {
                    List<UUID> players = new ArrayList<>();
                    while (result.next()) {
                        players.add(UUID.fromString(result.getString("uuid")));
                    }
                    return players;
                }
            }
        });
    }

    private static InventorySnapshot readInventorySnapshot(ResultSet result, UUID uuid) throws SQLException {
        return new InventorySnapshot(
                result.getLong("match_id"),
                uuid,
                result.getString("name"),
                result.getBytes("inventory"),
                result.getBytes("armor"),
                result.getBytes("offhand"),
                result.getBytes("cursor"),
                result.getString("game_mode"),
                result.getString("world"),
                result.getDouble("x"),
                result.getDouble("y"),
                result.getDouble("z"),
                result.getFloat("yaw"),
                result.getFloat("pitch"),
                result.getBoolean("allow_flight"),
                result.getBoolean("flying"),
                result.getDouble("health"),
                result.getInt("food"),
                result.getFloat("saturation"),
                result.getFloat("walk_speed"),
                result.getFloat("fly_speed"),
                result.getBoolean("gravity"),
                result.getBoolean("invulnerable"),
                result.getInt("restored") == 2);
    }

    public CompletableFuture<Void> markInventorySavedOffline(long matchId, UUID uuid) {
        if (matchId <= 0 || uuid == null) {
            return CompletableFuture.completedFuture(null);
        }
        return writeTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE inventory_snapshots SET restored = 2
                    WHERE match_id = ? AND uuid = ? AND restored = 0
                    """)) {
                statement.setLong(1, matchId);
                statement.setString(2, uuid.toString());
                if (statement.executeUpdate() != 0) {
                    markParticipantRestored(connection, matchId, uuid);
                }
            }
        });
    }

    public CompletableFuture<Void> markInventoryRestored(long matchId, UUID uuid) {
        if (matchId <= 0 || uuid == null) {
            return CompletableFuture.completedFuture(null);
        }
        return writeTransaction(connection -> {
            // 同一玩家较旧的快照已被本次恢复覆盖，避免将来重复应用。
            String sql = database.usingMySql() ? """
                    UPDATE inventory_snapshots AS snapshot
                    JOIN inventory_snapshots AS applied
                        ON applied.uuid = snapshot.uuid AND applied.match_id >= snapshot.match_id
                    SET snapshot.restored = 1, snapshot.restored_at = ?
                    WHERE snapshot.uuid = ? AND snapshot.restored IN (0, 2) AND applied.match_id = ?
                    """ : """
                    UPDATE inventory_snapshots AS snapshot SET restored = 1, restored_at = ?
                    WHERE snapshot.uuid = ? AND snapshot.restored IN (0, 2)
                      AND EXISTS (
                          SELECT 1 FROM inventory_snapshots AS applied
                          WHERE applied.match_id = ? AND applied.uuid = snapshot.uuid
                            AND applied.match_id >= snapshot.match_id
                      )
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setLong(1, System.currentTimeMillis());
                statement.setString(2, uuid.toString());
                statement.setLong(3, matchId);
                statement.executeUpdate();
            }
            markParticipantRestored(connection, matchId, uuid);
        });
    }

    public String inventoryReceiptKey() {
        return database.inventoryReceiptKey();
    }

    public CompletableFuture<Void> discardUnusedInventory(long matchId, UUID uuid) {
        if (matchId <= 0) {
            return CompletableFuture.completedFuture(null);
        }
        return retrySafeWrite(() -> database.submit(() -> {
            try (var statement = requireConnection().prepareStatement(
                    "DELETE FROM inventory_snapshots WHERE match_id = ? AND uuid = ?")) {
                statement.setLong(1, matchId);
                statement.setString(2, uuid.toString());
                statement.executeUpdate();
            }
            return null;
        }));
    }

    private static void markParticipantRestored(Connection connection, long matchId, UUID uuid) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE match_players SET restored = 1 WHERE match_id = ? AND uuid = ?")) {
            statement.setLong(1, matchId);
            statement.setString(2, uuid.toString());
            statement.executeUpdate();
        }
    }

    /**
     * 清理超过保留期的已恢复快照和已结束对局。
     */
    public CompletableFuture<Void> purgeOlderThan(int days) {
        int safeDays = Math.max(1, days);
        long cutoff = System.currentTimeMillis() - safeDays * 24L * 60L * 60L * 1000L;
        return writeTransaction(connection -> {
            // 保留能阻止旧版遗留快照被再次恢复的已完成快照。
            String snapshotPurge = database.usingMySql() ? """
                    DELETE snapshot FROM inventory_snapshots AS snapshot
                    LEFT JOIN match_records AS record_row ON record_row.id = snapshot.match_id
                        AND (record_row.status = 'RUNNING' OR snapshot.created_at >= ?)
                    LEFT JOIN inventory_snapshots AS older ON older.uuid = snapshot.uuid
                        AND older.restored IN (0, 2) AND older.match_id < snapshot.match_id
                    WHERE snapshot.restored = 1 AND record_row.id IS NULL AND older.match_id IS NULL
                    """ : """
                    DELETE FROM inventory_snapshots AS snapshot
                    WHERE snapshot.restored = 1
                      AND NOT EXISTS (
                          SELECT 1 FROM match_records AS record_row
                          WHERE record_row.id = snapshot.match_id
                            AND (record_row.status = 'RUNNING' OR snapshot.created_at >= ?)
                      )
                      AND NOT EXISTS (
                          SELECT 1 FROM inventory_snapshots AS older
                          WHERE older.uuid = snapshot.uuid AND older.restored IN (0, 2)
                            AND older.match_id < snapshot.match_id
                      )
                    """;
            try (PreparedStatement statement = connection.prepareStatement(snapshotPurge)) {
                statement.setLong(1, cutoff);
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    DELETE FROM match_players AS participant
                    WHERE NOT EXISTS (
                        SELECT 1 FROM match_records AS record_row
                        WHERE record_row.id = participant.match_id
                          AND (record_row.status = 'RUNNING' OR record_row.started_at >= ?)
                    )
                      AND NOT EXISTS (
                          SELECT 1 FROM inventory_snapshots AS snapshot
                          WHERE snapshot.match_id = participant.match_id
                      )
                    """)) {
                statement.setLong(1, cutoff);
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    DELETE FROM match_records AS record_row
                    WHERE record_row.started_at < ? AND record_row.status <> 'RUNNING'
                      AND NOT EXISTS (
                          SELECT 1 FROM inventory_snapshots AS snapshot
                          WHERE snapshot.match_id = record_row.id
                      )
                    """)) {
                statement.setLong(1, cutoff);
                statement.executeUpdate();
            }
        }).whenComplete((ignored, failure) -> {
            if (failure != null) {
                logFailure("purgeOlderThan", failure);
            }
        });
    }

    public CompletableFuture<Void> markRestored(long matchId, UUID uuid) {
        if (matchId <= 0 || uuid == null) {
            return CompletableFuture.completedFuture(null);
        }
        return database.execute(() -> {
            if (database.connection() == null) {
                return;
            }
            try (PreparedStatement statement = database.connection().prepareStatement(
                    "UPDATE match_players SET restored = 1 WHERE match_id = ? AND uuid = ?")) {
                statement.setLong(1, matchId);
                statement.setString(2, uuid.toString());
                statement.executeUpdate();
            } catch (SQLException exception) {
                logFailure("markRestored", exception);
            }
        });
    }

    public CompletableFuture<Void> finishMatch(long matchId, long endedAt, String winner,
                                               String endReason, List<PlayerResult> results) {
        if (matchId <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("无效的对局编号"));
        }
        return writeTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE match_records SET ended_at = ?, status = 'FINISHED', "
                            + "winner = ?, end_reason = ? WHERE id = ?")) {
                statement.setLong(1, endedAt);
                statement.setString(2, winner);
                statement.setString(3, endReason);
                statement.setLong(4, matchId);
                if (statement.executeUpdate() == 0) {
                    throw new SQLException("找不到对局记录: " + matchId);
                }
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE match_players SET dead = ?, online = 0, tasks_done = ?, "
                            + "tasks_total = ?, result = ?, restored = CASE WHEN restored = 0 THEN ? ELSE restored END, "
                            + "left_at = COALESCE(left_at, ?) WHERE match_id = ? AND uuid = ?")) {
                for (PlayerResult result : results) {
                    statement.setBoolean(1, result.dead());
                    statement.setInt(2, result.tasksDone());
                    statement.setInt(3, result.tasksTotal());
                    statement.setString(4, result.result());
                    statement.setBoolean(5, result.restored());
                    statement.setLong(6, endedAt);
                    statement.setLong(7, matchId);
                    statement.setString(8, result.uuid().toString());
                    statement.addBatch();
                }
                statement.executeBatch();
            }
        });
    }

    public CompletableFuture<Void> finishMatchEventually(long matchId, long endedAt, String winner,
                                                        String endReason, List<PlayerResult> results) {
        return retrySafeWrite(() -> finishMatch(matchId, endedAt, winner, endReason, results));
    }

    private CompletableFuture<Void> retrySafeWrite(Supplier<CompletableFuture<Void>> write) {
        if (!database.usingMySql()) {
            return write.get();
        }
        var result = new CompletableFuture<Void>();
        attemptWrite(write, result);
        return result;
    }

    private void attemptWrite(Supplier<CompletableFuture<Void>> write, CompletableFuture<Void> result) {
        write.get().whenComplete((ignored, error) -> {
            if (error == null) {
                result.complete(null);
                return;
            }
            Throwable cause = error instanceof CompletionException ? error.getCause() : error;
            if (!database.isClosed() && cause instanceof SQLException sql
                    && sql.getSQLState() != null && sql.getSQLState().startsWith("08")) {
                CompletableFuture.delayedExecutor(3, TimeUnit.SECONDS).execute(() -> attemptWrite(write, result));
            } else {
                result.completeExceptionally(error);
            }
        });
    }

    /**
     * 供 debug/未来登录比对使用：最近的对局记录。
     */
    public CompletableFuture<List<String>> recentMatches(int limit) {
        return database.submit(() -> {
            if (database.connection() == null) {
                return List.of();
            }
            int safeLimit = Math.max(1, Math.min(50, limit));
            try (PreparedStatement statement = database.connection().prepareStatement(
                    "SELECT id, map_id, status, winner, started_at, ended_at, player_count "
                            + "FROM match_records ORDER BY id DESC LIMIT ?")) {
                statement.setInt(1, safeLimit);
                try (ResultSet result = statement.executeQuery()) {
                    java.util.ArrayList<String> lines = new java.util.ArrayList<>();
                    while (result.next()) {
                        lines.add("id=" + result.getLong("id")
                                + " map=" + result.getString("map_id")
                                + " status=" + result.getString("status")
                                + " winner=" + result.getString("winner")
                                + " players=" + result.getInt("player_count")
                                + " started=" + result.getLong("started_at")
                                + " ended=" + result.getLong("ended_at"));
                    }
                    return lines;
                }
            }
        });
    }

    private Connection requireConnection() throws SQLException {
        Connection connection = database.connection();
        if (connection == null) {
            throw new SQLException(database.backendName() + " 连接不可用");
        }
        return connection;
    }

    private CompletableFuture<Void> writeTransaction(SqlWrite write) {
        return database.submit(() -> inTransaction(requireConnection(), connection -> {
            write.execute(connection);
            return null;
        }));
    }

    private static <T> T inTransaction(Connection connection, SqlOperation<T> operation) throws SQLException {
        connection.setAutoCommit(false);
        T result;
        try {
            result = operation.execute(connection);
            connection.commit();
        } catch (SQLException | RuntimeException | Error failure) {
            try {
                connection.rollback();
                connection.setAutoCommit(true);
            } catch (SQLException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
                try {
                    connection.close();
                } catch (SQLException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
            }
            throw failure;
        }
        connection.setAutoCommit(true);
        return result;
    }

    @FunctionalInterface
    private interface SqlOperation<T> {
        T execute(Connection connection) throws SQLException;
    }

    @FunctionalInterface
    private interface SqlWrite {
        void execute(Connection connection) throws SQLException;
    }

    public void logFailure(String operation, Throwable error) {
        logger.log(Level.WARNING, "[MatchDB] " + operation + " 失败: " + error.getMessage(), error);
    }
}
