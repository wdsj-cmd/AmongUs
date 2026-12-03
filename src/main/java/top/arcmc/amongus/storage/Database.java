package top.arcmc.amongus.storage;

import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * SQLite / MySQL 单线程数据库执行器。
 *
 * 所有数据库读写都通过本类的 executor 执行；
 * 连接只在 DB 线程上使用，不阻塞区域线程/主线程。
 */
public final class Database {

    public record MySqlSettings(String host, int port, String database, String username, String password,
                               String sslMode) {
        public MySqlSettings {
            host = Objects.requireNonNull(host, "database.mysql.host").trim();
            if (host.contains(":") && !host.startsWith("[")) {
                host = "[" + host + "]";
            }
            if (!host.matches("[a-zA-Z0-9._-]+|\\[[0-9A-Fa-f:.]+\\]") || port < 1 || port > 65535) {
                throw new IllegalArgumentException("MySQL 主机名或端口无效");
            }
            if (database == null || !database.matches("[A-Za-z0-9_-]{1,64}")) {
                throw new IllegalArgumentException("MySQL 数据库名应为 1 到 64 个字母、数字、下划线或连字符");
            }
            if (username == null || username.isBlank()) {
                throw new IllegalArgumentException("MySQL 用户名不能为空");
            }
            password = Objects.requireNonNullElse(password, "");
            sslMode = Objects.requireNonNullElse(sslMode, "REQUIRED").trim().toUpperCase(Locale.ROOT);
            if (!Set.of("DISABLED", "PREFERRED", "REQUIRED", "VERIFY_CA", "VERIFY_IDENTITY").contains(sslMode)) {
                throw new IllegalArgumentException("MySQL ssl-mode 无效");
            }
        }
    }

    private final JavaPlugin plugin;
    private final File file;
    private final MySqlSettings mysql;
    private final ExecutorService executor;
    private Connection connection;
    private volatile String mysqlReceiptKey;
    private boolean initialized;
    private long lastUse;
    private long retryAfter;
    private volatile boolean closed;

    public Database(JavaPlugin plugin, String fileName) {
        this(plugin, new File(plugin.getDataFolder(), fileName), null);
    }

    public Database(JavaPlugin plugin, MySqlSettings settings) {
        this(plugin, null, Objects.requireNonNull(settings));
    }

    private Database(JavaPlugin plugin, File file, MySqlSettings mysql) {
        this.plugin = plugin;
        this.file = file;
        this.mysql = mysql;
        this.executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "AmongUs-DB");
            thread.setDaemon(true);
            return thread;
        });
        submit(() -> {
            if (!usingMySql()) {
                openSqlite();
            }
            return null;
        }).exceptionally(throwable -> {
            plugin.getLogger().warning(backendName() + " 初始化失败: " + throwable.getMessage());
            return null;
        });
    }

    private void openSqlite() throws Exception {
        if (!plugin.getDataFolder().exists() && !plugin.getDataFolder().mkdirs()) {
            throw new IllegalStateException("无法创建插件数据目录");
        }
        Class.forName("org.sqlite.JDBC");
        initialize(DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath()));
        plugin.getLogger().info("SQLite 已就绪: " + file.getAbsolutePath());
    }

    private void ensureMySqlConnection() throws Exception {
        long now = System.nanoTime();
        if (connection != null && !connection.isClosed()
                && (now - lastUse < TimeUnit.SECONDS.toNanos(15) || connection.isValid(2))) {
            return;
        }
        closeConnection();
        if (retryAfter != 0 && now - retryAfter < 0) {
            throw new SQLTransientConnectionException("MySQL 连接暂不可用，稍后重试", "08001");
        }
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
            Properties properties = new Properties();
            properties.setProperty("user", mysql.username());
            properties.setProperty("password", mysql.password());
            properties.setProperty("sslMode", mysql.sslMode());
            properties.setProperty("connectTimeout", "3000");
            properties.setProperty("socketTimeout", "5000");
            String url = "jdbc:mysql://" + mysql.host() + ":" + mysql.port() + "/" + mysql.database();
            Connection opened = DriverManager.getConnection(url, properties);
            if (initialized) {
                try {
                    if (!mysqlReceiptKey.equals(readMySqlReceiptKey(opened))) {
                        throw new SQLException("MySQL 数据库标识已变更，请重启后再连接");
                    }
                } catch (SQLException | RuntimeException failure) {
                    closeUnpublished(opened, failure);
                    throw failure;
                }
                connection = opened;
            } else {
                initialize(opened);
            }
            retryAfter = 0;
            plugin.getLogger().info("MySQL 已就绪: " + mysql.host() + ":" + mysql.port() + "/" + mysql.database());
        } catch (Exception failure) {
            retryAfter = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            throw failure;
        }
    }

    private void initialize(Connection opened) throws SQLException {
        try {
            createSchema(opened);
            opened.setAutoCommit(false);
            String receiptKey = usingMySql() ? loadMySqlReceiptKey(opened) : null;
            long now = System.currentTimeMillis();
            try (Statement statement = opened.createStatement()) {
                statement.executeUpdate("UPDATE match_records SET status = 'CRASHED', "
                        + "ended_at = COALESCE(ended_at, " + now + "), "
                        + "end_reason = COALESCE(end_reason, 'server-restart') WHERE status = 'RUNNING'");
                statement.executeUpdate("UPDATE match_players SET online = 0, "
                        + "left_at = COALESCE(left_at, " + now + ") WHERE online = 1");
            }
            opened.commit();
            opened.setAutoCommit(true);
            connection = opened;
            mysqlReceiptKey = receiptKey;
            initialized = true;
        } catch (SQLException | RuntimeException failure) {
            closeUnpublished(opened, failure);
            throw failure;
        }
    }

    private static void closeUnpublished(Connection opened, Throwable failure) {
        try {
            opened.close();
        } catch (SQLException closeFailure) {
            failure.addSuppressed(closeFailure);
        }
    }

    private void createSchema(Connection opened) throws SQLException {
        boolean mysqlBackend = usingMySql();
        String uuidType = mysqlBackend ? "CHAR(36) CHARACTER SET ascii" : "TEXT";
        String generatedId = mysqlBackend ? "BIGINT PRIMARY KEY AUTO_INCREMENT" : "INTEGER PRIMARY KEY AUTOINCREMENT";
        String tableOptions = mysqlBackend ? " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4" : "";
        String jsonType = mysqlBackend ? "LONGTEXT" : "TEXT";
        String blobType = mysqlBackend ? "LONGBLOB" : "BLOB";
        try (Statement statement = opened.createStatement()) {
            if (!mysqlBackend) {
                statement.execute("PRAGMA journal_mode=WAL");
                statement.execute("PRAGMA synchronous=NORMAL");
                statement.execute("PRAGMA busy_timeout=5000");
            }
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS player_settings (
                        uuid %s PRIMARY KEY NOT NULL,
                        settings_json %s NOT NULL,
                        updated_at BIGINT NOT NULL
                    )%s
                    """.formatted(uuidType, jsonType, tableOptions));
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS match_records (
                        id %s,
                        map_id TEXT NOT NULL,
                        map_name TEXT NOT NULL,
                        started_at BIGINT NOT NULL,
                        ended_at BIGINT,
                        status TEXT NOT NULL,
                        winner TEXT,
                        end_reason TEXT,
                        player_count INTEGER NOT NULL
                    )%s
                    """.formatted(generatedId, tableOptions));
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS match_players (
                        match_id BIGINT NOT NULL,
                        uuid %s NOT NULL,
                        name TEXT NOT NULL,
                        role TEXT,
                        faction TEXT,
                        dead INTEGER NOT NULL DEFAULT 0,
                        online INTEGER NOT NULL DEFAULT 1,
                        tasks_done INTEGER NOT NULL DEFAULT 0,
                        tasks_total INTEGER NOT NULL DEFAULT 0,
                        result TEXT,
                        restored INTEGER NOT NULL DEFAULT 0,
                        joined_at BIGINT NOT NULL,
                        left_at BIGINT,
                        PRIMARY KEY(match_id, uuid)%s
                    )%s
                    """.formatted(uuidType, mysqlBackend ? ", KEY idx_match_players_uuid (uuid)" : "", tableOptions));
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS inventory_snapshots (
                        match_id BIGINT NOT NULL,
                        uuid %s NOT NULL,
                        name TEXT NOT NULL,
                        inventory %s, armor %s, offhand %s, `cursor` %s,
                        game_mode TEXT,
                        world TEXT,
                        x DOUBLE, y DOUBLE, z DOUBLE, yaw DOUBLE, pitch DOUBLE,
                        allow_flight INTEGER NOT NULL DEFAULT 0,
                        flying INTEGER NOT NULL DEFAULT 0,
                        health DOUBLE, food INTEGER, saturation DOUBLE,
                        walk_speed DOUBLE, fly_speed DOUBLE,
                        gravity INTEGER NOT NULL DEFAULT 1,
                        invulnerable INTEGER NOT NULL DEFAULT 0,
                        created_at BIGINT NOT NULL,
                        restored INTEGER NOT NULL DEFAULT 0,
                        restored_at BIGINT,
                        PRIMARY KEY(match_id, uuid)%s
                    )%s
                    """.formatted(uuidType, blobType, blobType, blobType, blobType,
                    mysqlBackend ? ", KEY idx_inventory_pending (uuid, restored)" : "", tableOptions));
            if (!mysqlBackend) {
                statement.execute("CREATE INDEX IF NOT EXISTS idx_match_players_uuid ON match_players(uuid)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_inventory_pending ON inventory_snapshots(uuid, restored)");
                migrateSqliteCursor(statement);
            } else {
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS amongus_metadata (
                            id INTEGER PRIMARY KEY,
                            database_id CHAR(36) CHARACTER SET ascii NOT NULL
                        ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                        """);
            }
        }
    }

    private static String loadMySqlReceiptKey(Connection opened) throws SQLException {
        // 保存端口变更或重连后仍可使用的数据库身份，避免不同库的对局编号互相覆盖。
        try (var insert = opened.prepareStatement("""
                INSERT INTO amongus_metadata(id, database_id) VALUES(1, ?)
                ON DUPLICATE KEY UPDATE id = amongus_metadata.id
                """)) {
            insert.setString(1, UUID.randomUUID().toString());
            insert.executeUpdate();
        }
        return readMySqlReceiptKey(opened);
    }

    private static String readMySqlReceiptKey(Connection opened) throws SQLException {
        try (var statement = opened.createStatement();
             var row = statement.executeQuery("SELECT database_id FROM amongus_metadata WHERE id = 1")) {
            if (!row.next()) {
                throw new SQLException("MySQL 数据库标识缺失");
            }
            return OfflineInventoryStore.MATCH_KEY + "-" + UUID.fromString(row.getString(1));
        }
    }

    private static void migrateSqliteCursor(Statement statement) throws SQLException {
        try (var columns = statement.executeQuery("PRAGMA table_info(inventory_snapshots)")) {
            while (columns.next()) {
                if ("cursor".equalsIgnoreCase(columns.getString("name"))) {
                    return;
                }
            }
        }
        statement.execute("ALTER TABLE inventory_snapshots ADD COLUMN `cursor` BLOB");
    }

    public <T> CompletableFuture<T> submit(Callable<T> task) {
        return enqueue(task, usingMySql());
    }

    private synchronized <T> CompletableFuture<T> enqueue(Callable<T> task, boolean checkConnection) {
        CompletableFuture<T> future = new CompletableFuture<>();
        if (closed) {
            future.completeExceptionally(new IllegalStateException("数据库已关闭"));
            return future;
        }
        try {
            executor.execute(() -> {
                try {
                    if (checkConnection) {
                        ensureMySqlConnection();
                    }
                    future.complete(task.call());
                } catch (Throwable throwable) {
                    if (checkConnection && throwable instanceof SQLException sql && sql.getSQLState() != null
                            && sql.getSQLState().startsWith("08")) {
                        closeConnection();
                    }
                    future.completeExceptionally(throwable);
                } finally {
                    if (checkConnection) {
                        lastUse = System.nanoTime();
                    }
                }
            });
        } catch (RejectedExecutionException exception) {
            future.completeExceptionally(exception);
        }
        return future;
    }

    public CompletableFuture<Void> execute(Runnable task) {
        return submit(() -> {
            task.run();
            return null;
        });
    }

    /**
     * 仅供 DB 线程内部调用。
     */
    public Connection connection() {
        return connection;
    }

    public File file() {
        return file;
    }

    boolean usingMySql() {
        return mysql != null;
    }

    String inventoryReceiptKey() {
        return usingMySql() ? Objects.requireNonNull(mysqlReceiptKey, "MySQL 数据库尚未初始化")
                : OfflineInventoryStore.MATCH_KEY;
    }

    boolean isClosed() {
        return closed;
    }

    String backendName() {
        return usingMySql() ? "MySQL" : "SQLite";
    }

    private void closeConnection() {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException exception) {
            plugin.getLogger().warning("关闭 " + backendName() + " 连接失败: " + exception.getMessage());
        } finally {
            connection = null;
        }
    }

    public void close() {
        CompletableFuture<Void> closeFuture;
        synchronized (this) {
            if (closed) {
                return;
            }
            closeFuture = enqueue(() -> {
                closeConnection();
                return null;
            }, false);
            closed = true;
            executor.shutdown();
        }
        try {
            closeFuture.get(5, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // 关闭阶段不阻塞服务端太久
        }
        try {
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }
}
