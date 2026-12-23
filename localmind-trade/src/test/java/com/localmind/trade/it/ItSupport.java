package com.localmind.trade.it;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.common.mybatis.AuditMetaObjectHandler;
import com.localmind.trade.coupon.mapper.CouponTemplateMapper;
import com.localmind.trade.coupon.mapper.UserCouponMapper;
import com.localmind.trade.coupon.service.CouponService;
import com.localmind.trade.merchant.service.MerchantService;
import com.localmind.trade.order.mapper.OrderItemMapper;
import com.localmind.trade.order.mapper.OrderMapper;
import com.localmind.trade.order.mapper.OutboxEventMapper;
import com.localmind.trade.order.service.OrderNoGenerator;
import com.localmind.trade.order.service.OrderService;
import com.localmind.trade.order.service.StockService;
import com.localmind.trade.product.mapper.ProductMapper;
import com.localmind.trade.shop.mapper.ShopMapper;
import com.localmind.trade.shop.service.ShopService;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.mockito.Mockito;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.PrintWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Logger;

/**
 * 交易域集成测试的公共装配：真实 MySQL + 真实 Redis，不启动 Spring 容器。
 *
 * <p>本地开发库由 {@code scripts/dev-up.ps1} 提供：MySQL 监听 {@code 127.0.0.1:3307}，
 * 首次初始化后 root 为空密码、业务账号 {@code localmind/localmind}。本类默认用 root 连
 * {@code localmind_test} 库，连不上再依次回退到 {@code root/""}、{@code localmind/localmind}，
 * 并可自动建库。全部可用系统属性覆盖：{@code -Dlm.it.mysql.url}、{@code -Dlm.it.mysql.user}、
 * {@code -Dlm.it.mysql.password}、{@code -Dlm.it.redis.host}、{@code -Dlm.it.redis.port}、
 * {@code -Dlm.it.redis.database}。
 *
 * <p>没有 {@code @SpringBootTest}：{@code localmind-trade} 不依赖 {@code localmind-bootstrap}，
 * 所以这里手工装配 MyBatis-Plus（{@link MybatisSqlSessionFactoryBuilder}）并直接
 * {@code new} 出 Service。这样做的代价是<strong>没有 Spring 事务代理</strong>：Service 的
 * {@code @Transactional} 不会生效，失败分支不会回滚。因此集成测试只断言数据库层面的语义
 * （唯一索引、条件更新扣减、库存回补、优惠券回退、ZSet 增删），不用来验证事务回滚本身；
 * 需要“整体回滚”的断言仍由各 Service 的 Mockito 单测覆盖。
 */
final class ItSupport {

    /** MySQL 连接串；默认指向 dev-up 脚本拉起的实例，避免污染开发库 {@code localmind}。 */
    private static final String DEFAULT_MYSQL_URL = "jdbc:mysql://127.0.0.1:3307/localmind_test"
            + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
            + "&allowPublicKeyRetrieval=true&useSSL=false&rewriteBatchedStatements=true";

    private static final String MYSQL_URL = System.getProperty("lm.it.mysql.url", DEFAULT_MYSQL_URL);

    /** 集成测试要清理的表，子表在前；都不带外键，顺序只为可读。 */
    private static final List<String> TABLES = List.of(
            "order_item", "outbox_event", "orders", "user_coupon", "coupon_template", "product", "shop");

    private static String mysqlUser = System.getProperty("lm.it.mysql.user", "root");

    private static String mysqlPassword = System.getProperty("lm.it.mysql.password", "");

    private static volatile boolean mysqlResolved;

    private static volatile SqlSessionTemplate sqlSession;

    private static volatile LettuceConnectionFactory redisConnectionFactory;

    private ItSupport() {
    }

    /* ---------------------------------------------------------------- 可用性探测 */

    /**
     * 数据库是否可用。不可用时测试用 {@code Assumptions.assumeTrue} 跳过而不是失败，
     * 让没有本地 dev stack 的 CI 保持绿色。
     *
     * @return 能连上目标库（必要时已自动建库）时为 {@code true}
     */
    static boolean mysqlAvailable() {
        if (mysqlResolved) {
            return true;
        }
        synchronized (ItSupport.class) {
            if (!mysqlResolved) {
                mysqlResolved = probeMysql();
            }
            return mysqlResolved;
        }
    }

    private static boolean probeMysql() {
        for (String[] candidate : credentialCandidates()) {
            if (canConnect(MYSQL_URL, candidate[0], candidate[1])) {
                adoptCredentials(candidate);
                return true;
            }
        }
        for (String[] candidate : credentialCandidates()) {
            if (canConnect(serverUrl(), candidate[0], candidate[1]) && createDatabase(candidate)) {
                adoptCredentials(candidate);
                if (canConnect(MYSQL_URL, candidate[0], candidate[1])) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<String[]> credentialCandidates() {
        List<String[]> candidates = new ArrayList<>(3);
        candidates.add(new String[]{mysqlUser, mysqlPassword});
        addIfAbsent(candidates, new String[]{"root", ""});
        addIfAbsent(candidates, new String[]{"localmind", "localmind"});
        return candidates;
    }

    private static void addIfAbsent(List<String[]> candidates, String[] candidate) {
        for (String[] existing : candidates) {
            if (Arrays.equals(existing, candidate)) {
                return;
            }
        }
        candidates.add(candidate);
    }

    private static void adoptCredentials(String[] candidate) {
        mysqlUser = candidate[0];
        mysqlPassword = candidate[1];
    }

    private static boolean canConnect(String url, String user, String password) {
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            return connection.isValid(2);
        } catch (SQLException ex) {
            return false;
        }
    }

    private static boolean createDatabase(String[] candidate) {
        String database = databaseName();
        if (database.isEmpty()) {
            return false;
        }
        try (Connection connection = DriverManager.getConnection(serverUrl(), candidate[0], candidate[1]);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE IF NOT EXISTS `" + database + "` DEFAULT CHARACTER SET utf8mb4");
            return true;
        } catch (SQLException ex) {
            return false;
        }
    }

    /** 去掉库名后的连接串，用于“库还不存在”时建库。 */
    private static String serverUrl() {
        int slash = MYSQL_URL.lastIndexOf('/');
        if (slash < 0) {
            return MYSQL_URL;
        }
        int query = MYSQL_URL.indexOf('?', slash);
        String params = query < 0 ? "" : MYSQL_URL.substring(query);
        return MYSQL_URL.substring(0, slash + 1) + params;
    }

    private static String databaseName() {
        int slash = MYSQL_URL.lastIndexOf('/');
        if (slash < 0) {
            return "";
        }
        String rest = MYSQL_URL.substring(slash + 1);
        int query = rest.indexOf('?');
        return query < 0 ? rest : rest.substring(0, query);
    }

    /** Redis 是否可用；不可用时同样由调用方 assumption 跳过。 */
    static boolean redisAvailable() {
        try (RedisConnection connection = redisFactory().getConnection()) {
            return "PONG".equalsIgnoreCase(connection.ping());
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /* ---------------------------------------------------------------- 建表与清理 */

    /**
     * 执行 {@code localmind-bootstrap/src/main/resources/db/migration/V1__baseline.sql}。
     *
     * <p>脚本全部是 {@code CREATE TABLE IF NOT EXISTS}，可重复执行。V1 基线不在
     * trade 的测试类路径上，因此从模块目录向上找仓库根再读文件（surefire 的工作目录是
     * 模块目录，IDEA 里可能是仓库根，两种情况都能命中）。
     */
    static void executeSchema() throws IOException, SQLException {
        executeScript(schemaPath());
        // v1.3.0：shop 表新增公开信息列（Flyway V3）。集成测试不启动 Spring，Flyway 不会自动执行，
        // 因此这里在 V1 基线之后手动补跑；列已存在时跳过，保证多个测试类重复调用也幂等。
        Path followUp = schemaPath().resolveSibling("V3__shop_public_profile.sql");
        if (Files.isRegularFile(followUp) && !shopPublicProfileColumnsPresent()) {
            executeScript(followUp);
        }
    }

    private static void executeScript(Path script) throws IOException, SQLException {
        List<String> statements = splitStatements(Files.readString(script, StandardCharsets.UTF_8));
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    private static boolean shopPublicProfileColumnsPresent() throws SQLException {
        String sql = "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                + "AND TABLE_NAME = 'shop' AND COLUMN_NAME IN "
                + "('business_hours','avg_price','signature_dishes','source_url','source_collected_at')";
        try (Connection connection = connect(); PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet resultSet = statement.executeQuery()) {
            return resultSet.next() && resultSet.getInt(1) == 5;
        }
    }

    private static Path schemaPath() {
        Path directory = Paths.get("").toAbsolutePath();
        for (int depth = 0; depth < 4 && directory != null; depth++) {
            Path candidate = directory.resolve("localmind-bootstrap/src/main/resources/db/migration/V1__baseline.sql");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            directory = directory.getParent();
        }
        throw new IllegalStateException("找不到 localmind-bootstrap/src/main/resources/db/migration/V1__baseline.sql，"
                + "当前工作目录：" + Paths.get("").toAbsolutePath());
    }

    /**
     * 把脚本切成单条语句。V1 基线里没有存储过程/触发器，也没有含分号的字符串字面量，
     * 因此可以按“行尾分号”安全切分，同时丢掉 {@code --} 注释行。
     */
    private static List<String> splitStatements(String script) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String line : script.split("\n")) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("--")) {
                continue;
            }
            current.append(line).append('\n');
            if (trimmed.endsWith(";")) {
                statements.add(current.toString());
                current.setLength(0);
            }
        }
        if (!current.toString().isBlank()) {
            statements.add(current.toString());
        }
        return statements;
    }

    /** 清空本测试涉及的表，保证每个用例从空库开始。 */
    static void deleteAll() {
        for (String table : TABLES) {
            update("DELETE FROM `" + table + "`");
        }
    }

    /* ---------------------------------------------------------------- 裸 JDBC 工具 */

    static Connection connect() throws SQLException {
        if (!mysqlAvailable()) {
            throw new SQLException("MySQL 不可用：" + MYSQL_URL);
        }
        return DriverManager.getConnection(MYSQL_URL, mysqlUser, mysqlPassword);
    }

    /** 执行插入并返回自增主键。 */
    static long insert(String sql, Object... args) {
        try (Connection connection = connect();
             PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            bind(statement, args);
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                return keys.next() ? keys.getLong(1) : 0L;
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("插入失败：" + sql, ex);
        }
    }

    /** 执行更新/删除并返回受影响行数。 */
    static int update(String sql, Object... args) {
        try (Connection connection = connect();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, args);
            return statement.executeUpdate();
        } catch (SQLException ex) {
            throw new IllegalStateException("更新失败：" + sql, ex);
        }
    }

    static int queryInt(String sql, Object... args) {
        try (Connection connection = connect();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, args);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new IllegalStateException("查询无结果：" + sql);
                }
                return resultSet.getInt(1);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("查询失败：" + sql, ex);
        }
    }

    static long queryLong(String sql, Object... args) {
        try (Connection connection = connect();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, args);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new IllegalStateException("查询无结果：" + sql);
                }
                return resultSet.getLong(1);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("查询失败：" + sql, ex);
        }
    }

    /** 查询单列字符串，行不存在或列为 NULL 时返回 {@code null}。 */
    static String queryString(String sql, Object... args) {
        try (Connection connection = connect();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, args);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? resultSet.getString(1) : null;
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("查询失败：" + sql, ex);
        }
    }

    /** 查询单列金额。 */
    static BigDecimal queryDecimal(String sql, Object... args) {
        try (Connection connection = connect();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, args);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new IllegalStateException("查询无结果：" + sql);
                }
                return resultSet.getBigDecimal(1);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("查询失败：" + sql, ex);
        }
    }

    private static void bind(PreparedStatement statement, Object... args) throws SQLException {
        for (int index = 0; index < args.length; index++) {
            if (args[index] == null) {
                statement.setNull(index + 1, Types.NULL);
            } else {
                statement.setObject(index + 1, args[index]);
            }
        }
    }

    /* ---------------------------------------------------------------- MyBatis-Plus 装配 */

    private static SqlSessionTemplate session() {
        if (sqlSession == null) {
            synchronized (ItSupport.class) {
                if (sqlSession == null) {
                    sqlSession = buildSession();
                }
            }
        }
        return sqlSession;
    }

    private static SqlSessionTemplate buildSession() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        // 不设置 Environment 时 MybatisSqlSessionFactory#openSession 会抛 NPE
        configuration.setEnvironment(new Environment("localmind-it", new JdbcTransactionFactory(), dataSource()));
        // createdAt/updatedAt 是 @TableField(fill = ...)：MP 会把它们无条件拼进 INSERT，
        // 未注册 MetaObjectHandler 就会写入 NULL，撞上 NOT NULL 约束
        GlobalConfigUtils.getGlobalConfig(configuration).setMetaObjectHandler(new AuditMetaObjectHandler());
        for (Class<?> mapper : List.of(ShopMapper.class, ProductMapper.class, CouponTemplateMapper.class,
                UserCouponMapper.class, OrderMapper.class, OrderItemMapper.class, OutboxEventMapper.class)) {
            configuration.addMapper(mapper);
        }
        SqlSessionFactory sessionFactory = new MybatisSqlSessionFactoryBuilder().build(configuration);
        // SqlSessionTemplate 负责两件事：把 MySQL 1062 翻译成 DuplicateKeyException
        // （CouponService.receive 依赖它判定重复领取），以及每次调用后自动提交
        return new SqlSessionTemplate(sessionFactory);
    }

    private static DataSource dataSource() {
        return new DriverManagerDataSource();
    }

    static CouponService couponService() {
        return new CouponService(session().getMapper(UserCouponMapper.class),
                session().getMapper(CouponTemplateMapper.class));
    }

    static OrderService orderService() {
        SqlSessionTemplate session = session();
        ProductMapper productMapper = session.getMapper(ProductMapper.class);
        // ShopService#requireOpen 只读 shop 表，不触碰 MerchantService；这里用 mock 避免 NPE
        ShopService shopService = new ShopService(session.getMapper(ShopMapper.class),
                Mockito.mock(MerchantService.class));
        return new OrderService(
                shopService,
                productMapper,
                new StockService(productMapper),
                couponService(),
                new OrderNoGenerator(),
                session.getMapper(OrderMapper.class),
                session.getMapper(OrderItemMapper.class),
                session.getMapper(OutboxEventMapper.class),
                redis(),
                new ObjectMapper());
    }

    /* ---------------------------------------------------------------- Redis 装配 */

    static StringRedisTemplate redis() {
        StringRedisTemplate template = new StringRedisTemplate();
        template.setConnectionFactory(redisFactory());
        template.afterPropertiesSet();
        return template;
    }

    private static LettuceConnectionFactory redisFactory() {
        if (redisConnectionFactory == null) {
            synchronized (ItSupport.class) {
                if (redisConnectionFactory == null) {
                    RedisStandaloneConfiguration configuration = new RedisStandaloneConfiguration(
                            System.getProperty("lm.it.redis.host", "127.0.0.1"),
                            Integer.getInteger("lm.it.redis.port", 6379));
                    configuration.setDatabase(Integer.getInteger("lm.it.redis.database", 0));
                    LettuceConnectionFactory factory = new LettuceConnectionFactory(configuration);
                    factory.afterPropertiesSet();
                    redisConnectionFactory = factory;
                }
            }
        }
        return redisConnectionFactory;
    }

    /**
     * 一个只依赖 JDBC 驱动的最小 {@link DataSource}，让 MyBatis 不必引入连接池。
     */
    private static final class DriverManagerDataSource implements DataSource {

        @Override
        public Connection getConnection() throws SQLException {
            return ItSupport.connect();
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return DriverManager.getConnection(MYSQL_URL, username, password);
        }

        @Override
        public PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(PrintWriter out) {
        }

        @Override
        public void setLoginTimeout(int seconds) {
        }

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException("DriverManagerDataSource 不支持父 logger");
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            throw new SQLException("DriverManagerDataSource 不是 Wrapper");
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return false;
        }
    }
}
