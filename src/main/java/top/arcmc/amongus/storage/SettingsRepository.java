package top.arcmc.amongus.storage;

import top.arcmc.amongus.config.PluginConfig;
import top.arcmc.amongus.config.RoomSettings;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * player_settings 表读写。
 *
 * 只在 Database 的单线程上执行 SQL。
 */
public final class SettingsRepository {

    private final Database database;
    private final PluginConfig config;

    public SettingsRepository(Database database, PluginConfig config) {
        this.database = database;
        this.config = config;
    }

    public CompletableFuture<RoomSettings> load(UUID playerId) {
        return database.submit(() -> {
            if (database.connection() == null) {
                return null;
            }
            try (PreparedStatement statement = database.connection().prepareStatement(
                    "SELECT settings_json FROM player_settings WHERE uuid = ?")) {
                statement.setString(1, playerId.toString());
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) {
                        return null;
                    }
                    String json = result.getString("settings_json");
                    return RoomSettings.fromJson(json, config.defaultRoomSettings());
                }
            }
        });
    }

    public CompletableFuture<Void> save(UUID playerId, RoomSettings settings) {
        return database.submit(() -> {
            if (database.connection() == null) {
                return null;
            }
            try (PreparedStatement statement = database.connection().prepareStatement(
                    "INSERT INTO player_settings(uuid, settings_json, updated_at) VALUES(?, ?, ?) "
                            + (database.usingMySql()
                                    ? "AS incoming ON DUPLICATE KEY UPDATE settings_json = incoming.settings_json, updated_at = incoming.updated_at"
                                    : "ON CONFLICT(uuid) DO UPDATE SET settings_json = excluded.settings_json, updated_at = excluded.updated_at"))) {
                statement.setString(1, playerId.toString());
                statement.setString(2, settings.toJsonString());
                statement.setLong(3, System.currentTimeMillis());
                statement.executeUpdate();
            }
            return null;
        });
    }

    public CompletableFuture<Void> delete(UUID playerId) {
        return database.submit(() -> {
            if (database.connection() == null) {
                return null;
            }
            try (PreparedStatement statement = database.connection().prepareStatement(
                    "DELETE FROM player_settings WHERE uuid = ?")) {
                statement.setString(1, playerId.toString());
                statement.executeUpdate();
            }
            return null;
        });
    }
}
