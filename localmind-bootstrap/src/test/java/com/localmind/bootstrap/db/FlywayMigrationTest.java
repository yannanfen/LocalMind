package com.localmind.bootstrap.db;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Flyway 迁移集成测试（OP-MIG-05）：不启动 Spring 上下文，直接用 Flyway API + JDBC 验证 V1 基线。
 *
 * <p>运行前提：
 * <ul>
 *     <li>MySQL 8（基线 DDL 使用 utf8mb4_0900_ai_ci），本机默认 127.0.0.1:3307；</li>
 *     <li>root 账号，密码取环境变量 {@code MYSQL_TEST_ROOT_PASSWORD}（缺省为空串，CI 注入 root）；</li>
 *     <li>端口可用环境变量 {@code MYSQL_PORT} 覆盖。</li>
 * </ul>
 * 连不上 MySQL（或没有 root 权限）时通过 JUnit Assumptions 跳过，而不是把测试判成失败。
 * 每个测试使用独立随机库，@AfterEach 统一 DROP DATABASE IF EXISTS。
 */
class FlywayMigrationTest {

    /** 本机默认 3307；CI 通过 MYSQL_PORT 注入实际端口。 */
    private static final String MYSQL_HOST = System.getenv().getOrDefault("MYSQL_HOST", "127.0.0.1");
    private static final String MYSQL_PORT = System.getenv().getOrDefault("MYSQL_PORT", "3307");
    private static final String MYSQL_USER = "root";
    private static final String MYSQL_PASSWORD = System.getenv().getOrDefault("MYSQL_TEST_ROOT_PASSWORD", "");

    /** 连接参数：本地/CI 的 MySQL 通常无证书，关 SSL 并允许取公钥；短超时保证没有 MySQL 时快速跳过。 */
    private static final String CONNECTION_PARAMS =
            "?sslMode=DISABLED&allowPublicKeyRetrieval=true&connectTimeout=3000&socketTimeout=60000";

    /** 库名白名单：只允许小写字母、数字、下划线；拼接 DDL 前必须校验。 */
    private static final Pattern SAFE_DATABASE_NAME = Pattern.compile("^[a-z0-9_]{1,64}$");

    /** V1 基线业务表数量（20 张，不含 flyway_schema_history）。 */
    private static final int BASELINE_TABLE_COUNT = 20;

    /** 当前测试创建的临时库，@AfterEach 统一清理。 */
    private final List<String> temporaryDatabases = new ArrayList<>();

    @AfterEach
    void dropTemporaryDatabases() {
        for (String database : temporaryDatabases) {
            if (!SAFE_DATABASE_NAME.matcher(database).matches()) {
                continue;
            }
            // 清理失败只记录告警，不覆盖测试本身的结论。
            try (Connection connection = DriverManager.getConnection(serverUrl(), MYSQL_USER, MYSQL_PASSWORD);
                 Statement statement = connection.createStatement()) {
                statement.executeUpdate("DROP DATABASE IF EXISTS `" + database + "`");
            } catch (SQLException e) {
                System.err.println("[FlywayMigrationTest] 清理临时库失败 " + database + "：" + e.getMessage());
            }
        }
        temporaryDatabases.clear();
    }

    @Test
    void emptyDatabaseMigratesToV1() throws SQLException {
        String database = createEmptyDatabase();

        Flyway flyway = Flyway.configure()
                .dataSource(databaseUrl(database), MYSQL_USER, MYSQL_PASSWORD)
                .locations("classpath:db/migration")
                .load();

        MigrateResult first = flyway.migrate();
        assertTrue(first.success, "空库首次迁移应成功");
        assertEquals(3, first.migrationsExecuted, "空库应执行 V1 基线 + V2 AI 预算列 + V3 店铺公开信息三组迁移");

        MigrationVersion version1 = MigrationVersion.fromVersion("1");
        MigrationVersion version2 = MigrationVersion.fromVersion("2");
        MigrationVersion version3 = MigrationVersion.fromVersion("3");
        MigrationInfo[] applied = flyway.info().applied();
        assertTrue(Arrays.stream(applied).anyMatch(info -> version1.equals(info.getVersion())),
                "flyway_schema_history 应包含 version=1 的迁移记录");
        assertTrue(Arrays.stream(applied).anyMatch(info -> version2.equals(info.getVersion())),
                "flyway_schema_history 应包含 version=2 的迁移记录");
        assertTrue(Arrays.stream(applied).anyMatch(info -> version3.equals(info.getVersion())),
                "flyway_schema_history 应包含 version=3 的迁移记录");
        assertEquals(5, countShopPublicColumns(database), "V3 应为 shop 表新增 5 个公开信息列");

        assertEquals(BASELINE_TABLE_COUNT, countBusinessTables(database),
                "V1 基线应创建 " + BASELINE_TABLE_COUNT + " 张业务表（排除 flyway_schema_history）");

        // 幂等：已是最新版本时再次 migrate 不应执行任何迁移。
        MigrateResult second = flyway.migrate();
        assertTrue(second.success, "重复迁移应成功");
        assertEquals(0, second.migrationsExecuted, "已是最新版本时 migrationsExecuted 应为 0");
    }

    @Test
    void existingSchemaIsBaselined() throws SQLException {
        String database = createEmptyDatabase();

        // 模拟“已有库”：先手工建 user 表，Flyway 应识别非空 schema 并写入 baseline 记录。
        try (Connection connection = DriverManager.getConnection(databaseUrl(database), MYSQL_USER, MYSQL_PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE `user` (id BIGINT PRIMARY KEY)");
        }

        Flyway flyway = Flyway.configure()
                .dataSource(databaseUrl(database), MYSQL_USER, MYSQL_PASSWORD)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion("0")
                .load();

        // V1 全部是 CREATE TABLE IF NOT EXISTS，已有 user 表时不应因重复建表失败。
        MigrateResult result = flyway.migrate();
        assertTrue(result.success, "已有库执行 baseline + V1 应成功");
        assertEquals(3, result.migrationsExecuted, "baseline 之后应执行 V1 + V2 + V3 三条迁移");

        List<String> history = readHistory(database);
        assertTrue(history.contains("0/BASELINE"),
                "flyway_schema_history 应包含 version=0/type=BASELINE，实际为 " + history);
        assertTrue(history.contains("1/SQL"),
                "flyway_schema_history 应包含 version=1/type=SQL，实际为 " + history);
        assertTrue(history.contains("2/SQL"),
                "flyway_schema_history 应包含 version=2/type=SQL，实际为 " + history);
        assertTrue(history.contains("3/SQL"),
                "flyway_schema_history 应包含 version=3/type=SQL，实际为 " + history);

        // user 表已存在且 V1 使用 IF NOT EXISTS，迁移后业务表总数仍应为 20。
        assertEquals(BASELINE_TABLE_COUNT, countBusinessTables(database),
                "baseline 场景下 V1 不应重复建表，业务表总数仍应为 " + BASELINE_TABLE_COUNT);
    }

    // ------------------------------------------------------------------
    // 辅助方法
    // ------------------------------------------------------------------

    private String createEmptyDatabase() {
        String database = "localmind_flyway_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        requireSafeName(database);
        try (Connection connection = DriverManager.getConnection(serverUrl(), MYSQL_USER, MYSQL_PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE DATABASE `" + database
                    + "` DEFAULT CHARACTER SET utf8mb4");
        } catch (SQLException e) {
            // 无 MySQL 或无 root 权限时跳过，避免本机/CI 因环境缺失而硬失败。
            Assumptions.assumeTrue(false,
                    "无法创建临时库（MySQL " + MYSQL_HOST + ":" + MYSQL_PORT + " 不可用或缺少 root 权限）："
                            + e.getMessage());
        }
        temporaryDatabases.add(database);
        return database;
    }

    private int countShopPublicColumns(String database) throws SQLException {
        requireSafeName(database);
        String sql = "SELECT COUNT(*) FROM information_schema.columns "
                + "WHERE table_schema = ? AND table_name = 'shop' AND column_name IN "
                + "('business_hours','avg_price','signature_dishes','source_url','source_collected_at')";
        try (Connection connection = DriverManager.getConnection(databaseUrl(database), MYSQL_USER, MYSQL_PASSWORD);
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, database);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertTrue(resultSet.next(), "统计列数量应返回一行结果");
                return resultSet.getInt(1);
            }
        }
    }

    private int countBusinessTables(String database) throws SQLException {
        requireSafeName(database);
        String sql = "SELECT COUNT(*) FROM information_schema.tables "
                + "WHERE table_schema = ? AND table_type = 'BASE TABLE' "
                + "AND table_name <> 'flyway_schema_history'";
        try (Connection connection = DriverManager.getConnection(databaseUrl(database), MYSQL_USER, MYSQL_PASSWORD);
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, database);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertTrue(resultSet.next(), "统计表数量应返回一行结果");
                return resultSet.getInt(1);
            }
        }
    }

    private List<String> readHistory(String database) throws SQLException {
        requireSafeName(database);
        List<String> rows = new ArrayList<>();
        String sql = "SELECT `version`, `type` FROM flyway_schema_history ORDER BY installed_rank";
        try (Connection connection = DriverManager.getConnection(databaseUrl(database), MYSQL_USER, MYSQL_PASSWORD);
             PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet resultSet = statement.executeQuery()) {
            while (resultSet.next()) {
                rows.add(resultSet.getString("version") + "/" + resultSet.getString("type"));
            }
        }
        return rows;
    }

    private static String serverUrl() {
        return "jdbc:mysql://" + MYSQL_HOST + ":" + MYSQL_PORT + "/" + CONNECTION_PARAMS;
    }

    private static String databaseUrl(String database) {
        requireSafeName(database);
        return "jdbc:mysql://" + MYSQL_HOST + ":" + MYSQL_PORT + "/" + database + CONNECTION_PARAMS;
    }

    private static void requireSafeName(String database) {
        if (database == null || !SAFE_DATABASE_NAME.matcher(database).matches()) {
            throw new IllegalArgumentException("非法库名（只允许 [a-z0-9_]）：" + database);
        }
    }
}
