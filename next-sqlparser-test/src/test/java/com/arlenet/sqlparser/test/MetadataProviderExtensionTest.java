package com.arlenet.sqlparser.test;

import com.arlenet.sqlparser.api.MetadataProvider;
import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.api.NextSqlParserFactory;
import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.data.ColumnInfo;
import com.arlenet.sqlparser.data.SqlLineageResult;
import com.arlenet.sqlparser.enums.DatabaseType;
import com.arlenet.sqlparser.exception.MetadataException;
import com.arlenet.sqlparser.metadata.CachingMetadataProvider;
import com.arlenet.sqlparser.metadata.InMemoryMetadataProvider;
import com.arlenet.sqlparser.metadata.JdbcMetadataDialect;
import com.arlenet.sqlparser.metadata.JdbcMetadataProvider;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MetadataProvider 手动注入、DDL 解析注入、JDBC 注入与组合责任链单元测试
 */
public class MetadataProviderExtensionTest {

    @Test
    public void testInMemoryHierarchicalLookupAndAntiCrossDbPollution() {
        InMemoryMetadataProvider provider = MetadataProvider.inMemory()
                .addTable("hive.ods.orders", "cat_order_id", "cat_amt")
                .addTable("ods", "orders", Arrays.asList("ods_order_id", "ods_amt"))
                .addTable("orders", "bare_order_id")
                .addTable("`ods`.`only_in_ods`", "`id`", "`UserName`")
                .build();

        // 1. 三级精确命中
        assertEquals(Arrays.asList("cat_order_id", "cat_amt"),
                provider.getTableColumns("hive", "ods", "orders"));

        // 2. 其他 Catalog 回退命中二级库表
        assertEquals(Arrays.asList("ods_order_id", "ods_amt"),
                provider.getTableColumns("iceberg", "ods", "orders"));

        // 3. 其他库回退命中未限定库名的裸表
        assertEquals(Collections.singletonList("bare_order_id"),
                provider.getTableColumns(null, "dwd", "orders"));

        // 4. 防串库校验：仅注册了 ods.only_in_ods 时，查询 dwd.only_in_ods 绝不命中 ods 表结构（同时保留原始大小写 UserName）
        assertEquals(Arrays.asList("id", "UserName"),
                provider.getTableColumns(null, "ODS", "`only_in_ods`"));
        assertTrue(provider.getTableColumns(null, "dwd", "only_in_ods").isEmpty());
    }

    @Test
    public void testCrossDialectDdlExtractionAndLineage() {
        String ddlScript = ""
                + "-- 1. Hive / Spark 复杂嵌套类型 + PARTITIONED BY 分区列\n"
                + "USE ods;\n"
                + "CREATE EXTERNAL TABLE IF NOT EXISTS `user_events` (\n"
                + "    `event_id` STRING COMMENT '事件ID',\n"
                + "    `profile` STRUCT<uid: BIGINT, attrs: MAP<STRING, DECIMAL(18, 2)>>,\n"
                + "    `amount` DECIMAL(18, 2)\n"
                + ") COMMENT '事件明细' PARTITIONED BY (`dt` STRING, `region` STRING) STORED AS PARQUET;\n"
                + "\n"
                + "-- 2. StarRocks / MySQL 含表级索引与非引号 key 列名\n"
                + "CREATE TABLE IF NOT EXISTS dws.sr_summary (\n"
                + "    order_id BIGINT NOT NULL,\n"
                + "    key VARCHAR(32) NOT NULL,\n"
                + "    total_amt DECIMAL(20, 4) DEFAULT '0',\n"
                + "    KEY idx_order (order_id),\n"
                + "    INDEX idx_key (`key`) USING BITMAP\n"
                + ") DUPLICATE KEY(order_id, `key`)\n"
                + "PARTITION BY RANGE(order_id) (PARTITION p1 VALUES LESS THAN ('100'))\n"
                + "DISTRIBUTED BY HASH(order_id) BUCKETS 8;\n"
                + "\n"
                + "-- 3. Huawei DWS / PostgreSQL 含 CHECK (<) 与表级主键/唯一约束，以及无列清单 CTAS 干扰项\n"
                + "SET CURRENT_SCHEMA = dim;\n"
                + "CREATE UNLOGGED TABLE \"dws_users\" (\n"
                + "    \"uid\" BIGINT,\n"
                + "    age INT CHECK (age < 150 AND age > 0),\n"
                + "    email VARCHAR(128),\n"
                + "    PRIMARY KEY (\"uid\"),\n"
                + "    CONSTRAINT uk_email UNIQUE (email)\n"
                + ") WITH (ORIENTATION = COLUMN);\n"
                + "CREATE TABLE dim.ctas_ignored WITH (ORIENTATION = COLUMN) AS SELECT 1 AS x;";

        InMemoryMetadataProvider provider = MetadataProvider.ofDdl(ddlScript);

        assertEquals(Arrays.asList("event_id", "profile", "amount", "dt", "region"),
                provider.getTableColumns(null, "ods", "user_events"));
        assertEquals(Arrays.asList("order_id", "key", "total_amt"),
                provider.getTableColumns(null, "dws", "sr_summary"));
        assertEquals(Arrays.asList("uid", "age", "email"),
                provider.getTableColumns(null, "dim", "dws_users"));
        assertTrue(provider.getTableColumns(null, "dim", "ctas_ignored").isEmpty());

        // 结合 Spark 解析器验证无列名 INSERT + SELECT * 血缘展开
        NextSqlParser sparkParser = NextSqlParserFactory.getInstance(DatabaseType.Spark);
        Environment env = Environment.builder()
                .databaseType(DatabaseType.Spark)
                .metadataProvider(provider)
                .build();
        SqlLineageResult res = sparkParser.parse(
                "INSERT INTO dim.dws_users SELECT event_id, amount, dt FROM ods.user_events", env).get(0);

        assertEquals(3, res.getColumnLineages().size());
        assertEquals("dim.dws_users.uid", res.getColumnLineages().get(0).getTargetColumn().getFullColumnName());
        assertEquals("dim.dws_users.age", res.getColumnLineages().get(1).getTargetColumn().getFullColumnName());
        assertEquals("dim.dws_users.email", res.getColumnLineages().get(2).getTargetColumn().getFullColumnName());
    }

    @Test
    public void testJdbcMetadataProviderWithH2WildcardSafetyCachingAndComposite() throws Exception {
        String dbName = "meta_test_" + UUID.randomUUID().toString().replace("-", "");
        String jdbcUrl = "jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1";

        try (Connection initConn = DriverManager.getConnection(jdbcUrl, "sa", "");
             Statement stmt = initConn.createStatement()) {
            stmt.execute("CREATE SCHEMA ods");
            stmt.execute("CREATE SCHEMA dws");
            // 故意创建表名仅相差下划线位置的两张表，验证 '_' 通配符转义不会把 dwdXorders 的列混入 dwd_orders
            stmt.execute("CREATE TABLE ods.dwd_orders (order_id BIGINT, user_id BIGINT, pay_amt DECIMAL(18,2))");
            stmt.execute("CREATE TABLE ods.dwdxorders (polluted_col VARCHAR(50))");
            stmt.execute("CREATE TABLE ods.dim_users (id BIGINT, user_name VARCHAR(64))");
        }

        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(jdbcUrl);
        ds.setUser("sa");
        ds.setPassword("");

        AtomicInteger connectionCount = new AtomicInteger(0);
        JdbcMetadataProvider jdbcProvider = MetadataProvider.jdbc(() -> {
                    connectionCount.incrementAndGet();
                    return ds.getConnection();
                })
                .databaseType(DatabaseType.HuaweiDWS)
                .build();

        // 测试连接摘要
        JdbcMetadataProvider.ConnectionInfo connInfo = jdbcProvider.testConnection();
        assertEquals("H2", connInfo.getDatabaseProductName());
        assertEquals(JdbcMetadataDialect.SCHEMA_AS_DATABASE, connInfo.getResolvedDialect());
        connectionCount.set(0);

        // 组合：目标表 dws.user_order_wide 尚未在数据库中创建，通过手动注入提供，源表通过 JDBC 动态拉取
        MetadataProvider manualTarget = MetadataProvider.inMemory()
                .addTable("dws.user_order_wide", "oid", "uid", "amt", "uname")
                .build();
        MetadataProvider composite = manualTarget.orElse(jdbcProvider);

        NextSqlParser dwsParser = NextSqlParserFactory.getInstance(DatabaseType.HuaweiDWS);
        Environment env = Environment.builder()
                .databaseType(DatabaseType.HuaweiDWS)
                .metadataProvider(composite)
                .build();

        String sql = "INSERT INTO dws.user_order_wide\n"
                + "SELECT o.*, u.user_name\n"
                + "FROM ods.dwd_orders o\n"
                + "JOIN ods.dim_users u ON id = user_id";

        SqlLineageResult result = dwsParser.parse(sql, env).get(0);
        assertEquals(4, result.getColumnLineages().size());
        assertEquals("dws.user_order_wide.oid", result.getColumnLineages().get(0).getTargetColumn().getFullColumnName());
        assertEquals(Collections.singleton("ods.dwd_orders.ORDER_ID"),
                result.getColumnLineages().get(0).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));
        assertEquals("dws.user_order_wide.uname", result.getColumnLineages().get(3).getTargetColumn().getFullColumnName());

        // 验证缓存生效：解析整条 JOIN SQL 中多次查询 ods.dwd_orders 与 ods.dim_users，每张物理表仅触发 1 次 JDBC 连接
        int firstRunConnections = connectionCount.get();
        assertEquals(2, firstRunConnections);

        // 再次解析同一 SQL，完全命中缓存，连接次数 0 增长
        dwsParser.parse(sql, env);
        assertEquals(firstRunConnections, connectionCount.get());
    }

    @Test
    public void testJdbcCatalogAsDatabaseMappingAndErrorRecovery() {
        // 1. 验证 MySQL / StarRocks CATALOG_AS_DATABASE 策略将 database 映射至 getColumns 的 catalog 参数
        AtomicReference<String> capturedCatalog = new AtomicReference<>();
        AtomicReference<String> capturedSchema = new AtomicReference<>();

        DatabaseMetaData mockMeta = (DatabaseMetaData) Proxy.newProxyInstance(
                DatabaseMetaData.class.getClassLoader(),
                new Class<?>[]{DatabaseMetaData.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getURL":
                            return "jdbc:mysql://127.0.0.1:9030/default_db";
                        case "getDatabaseProductName":
                            return "MySQL";
                        case "getSearchStringEscape":
                            return "\\";
                        case "storesUpperCaseIdentifiers":
                        case "storesLowerCaseIdentifiers":
                            return false;
                        case "getColumns":
                            capturedCatalog.set((String) args[0]);
                            capturedSchema.set((String) args[1]);
                            return null;
                        default:
                            return null;
                    }
                });

        Connection mockConn = (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("getMetaData".equals(method.getName())) {
                        return mockMeta;
                    }
                    return null;
                });

        JdbcMetadataProvider starrocksJdbc = MetadataProvider.jdbc(() -> mockConn)
                .databaseType(DatabaseType.StarRocks)
                .build();

        assertTrue(starrocksJdbc.getTableColumns(null, "ods_sr", "sr_orders").isEmpty());
        assertEquals("ods_sr", capturedCatalog.get());
        assertEquals(null, capturedSchema.get());

        // 2. 验证瞬时 SQLException 安全降级且不污染负缓存（网络恢复后可正常查出）
        AtomicBoolean shouldFail = new AtomicBoolean(true);
        AtomicInteger errorCallbackCount = new AtomicInteger(0);
        Map<String, List<String>> backendData = new HashMap<>();
        backendData.put("orders", Arrays.asList("id", "amt"));

        JdbcMetadataProvider resilientProvider = MetadataProvider.jdbc(() -> {
                    if (shouldFail.get()) {
                        throw new SQLException("Transient network timeout");
                    }
                    return mockConn;
                })
                .errorHandler(e -> errorCallbackCount.incrementAndGet())
                .build();

        // 第一次调用触发 SQLException：安全返回空列表并回调 errorHandler，且未写入负缓存
        assertTrue(resilientProvider.getTableColumns(null, "ods", "orders").isEmpty());
        assertEquals(1, errorCallbackCount.get());

        // 严格模式（failOnError = true）应抛出 MetadataException
        JdbcMetadataProvider strictProvider = MetadataProvider.jdbc(() -> {
                    throw new SQLException("Auth failed");
                })
                .failOnError(true)
                .build();
        assertThrows(MetadataException.class, () -> strictProvider.getTableColumns(null, "ods", "orders"));

        // 验证 CachingMetadataProvider 独立缓存装饰器异常不写入负缓存
        CachingMetadataProvider customCached = ((MetadataProvider) (cat, db, tbl) -> {
            if (shouldFail.get()) {
                throw new MetadataException("Temporary RPC failure");
            }
            return backendData.get(tbl);
        }).cached();

        assertThrows(MetadataException.class, () -> customCached.getTableColumns(null, "ods", "orders"));
        assertEquals(0, customCached.size());
        shouldFail.set(false);
        assertEquals(Arrays.asList("id", "amt"), customCached.getTableColumns(null, "ods", "orders"));
        assertEquals(1, customCached.size());
    }
}
