package com.arlenet.sqlparser.web;

import com.arlenet.sqlparser.api.MetadataProvider;
import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.api.NextSqlParserFactory;
import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.data.SqlLineageResult;
import com.arlenet.sqlparser.enums.DatabaseType;
import com.arlenet.sqlparser.exception.SqlParseException;
import com.arlenet.sqlparser.metadata.JdbcMetadataDialect;
import com.arlenet.sqlparser.metadata.JdbcMetadataProvider;
import com.arlenet.sqlparser.util.SqlSplitter;
import com.arlenet.sqlparser.web.dto.GraphData;
import com.arlenet.sqlparser.web.dto.JdbcConfigDto;
import com.arlenet.sqlparser.web.dto.ParseRequest;
import com.arlenet.sqlparser.web.dto.ParseResponse;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * REST API 处理器：/api/engines、/api/parse、/api/metadata/test-jdbc、/api/metadata/clear-cache
 */
public class LineageApiHandler implements HttpHandler {

    private static final int MAX_JDBC_PROVIDER_POOL = 16;

    private final ObjectMapper objectMapper;
    private final Map<JdbcPoolKey, JdbcMetadataProvider> jdbcProviderPool;

    public LineageApiHandler() {
        this.objectMapper = new ObjectMapper();
        this.objectMapper.configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false);
        this.objectMapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        this.jdbcProviderPool = Collections.synchronizedMap(
                new LinkedHashMap<JdbcPoolKey, JdbcMetadataProvider>(16, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<JdbcPoolKey, JdbcMetadataProvider> eldest) {
                        return size() > MAX_JDBC_PROVIDER_POOL;
                    }
                });
        // 设置全局 JDBC 连接登录超时（秒），防止错误地址导致长时间挂起
        if (DriverManager.getLoginTimeout() <= 0) {
            DriverManager.setLoginTimeout(8);
        }
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();

        // CORS headers for local dev convenience
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");

        if ("OPTIONS".equalsIgnoreCase(method)) {
            exchange.sendResponseHeaders(204, -1);
            return;
        }

        if ("/api/info".equals(path) && "GET".equalsIgnoreCase(method)) {
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("name", "next-sqlparser");
            info.put("version", SqlParserWebApplication.getVersion());
            writeJson(exchange, 200, info);
            return;
        }

        if ("/api/engines".equals(path) && "GET".equalsIgnoreCase(method)) {
            writeJson(exchange, 200, listEngines());
            return;
        }

        if ("/api/parse".equals(path) && "POST".equalsIgnoreCase(method)) {
            try (InputStream is = exchange.getRequestBody()) {
                ParseRequest req = objectMapper.readValue(is, ParseRequest.class);
                ParseResponse resp = parse(req);
                writeJson(exchange, 200, resp);
            } catch (Throwable t) {
                ParseResponse err = ParseResponse.builder()
                        .success(false)
                        .errorMessage("请求解析失败: " + (t.getMessage() != null ? t.getMessage() : t.toString()))
                        .build();
                writeJson(exchange, 400, err);
            }
            return;
        }

        if ("/api/metadata/test-jdbc".equals(path) && "POST".equalsIgnoreCase(method)) {
            try (InputStream is = exchange.getRequestBody()) {
                JdbcTestRequestDto testReq = objectMapper.readValue(is, JdbcTestRequestDto.class);
                Map<String, Object> resp = testJdbcConnection(testReq);
                writeJson(exchange, 200, resp);
            } catch (Throwable t) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("success", false);
                err.put("errorMessage", "请求格式无效: " + (t.getMessage() != null ? t.getMessage() : t.toString()));
                writeJson(exchange, 400, err);
            }
            return;
        }

        if ("/api/metadata/clear-cache".equals(path) && "POST".equalsIgnoreCase(method)) {
            int clearedProviders;
            synchronized (jdbcProviderPool) {
                clearedProviders = jdbcProviderPool.size();
                for (JdbcMetadataProvider p : jdbcProviderPool.values()) {
                    p.clearCache();
                }
                jdbcProviderPool.clear();
            }
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("success", true);
            resp.put("clearedProviders", clearedProviders);
            resp.put("message", "已清空服务端 JDBC 元数据缓存");
            writeJson(exchange, 200, resp);
            return;
        }

        Map<String, Object> notFound = new LinkedHashMap<>();
        notFound.put("error", "Not Found: " + path);
        writeJson(exchange, 404, notFound);
    }

    public List<Map<String, Object>> listEngines() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (DatabaseType type : DatabaseType.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", type.name());
            item.put("name", displayName(type));
            item.put("samples", sampleSqls(type));
            list.add(item);
        }
        return list;
    }

    public Map<String, Object> testJdbcConnection(JdbcTestRequestDto req) {
        long start = System.currentTimeMillis();
        Map<String, Object> result = new LinkedHashMap<>();
        if (req == null || trimToNull(req.getUrl()) == null) {
            result.put("success", false);
            result.put("errorMessage", "JDBC URL 不能为空");
            result.put("elapsedMs", System.currentTimeMillis() - start);
            return result;
        }
        try {
            JdbcDriverLoader.loadDriversFromDirectory("./drivers");
            DatabaseType dbType = resolveDatabaseType(req.getEngine());
            JdbcMetadataProvider provider = createJdbcProvider(dbType, req, false);
            JdbcMetadataProvider.ConnectionInfo info = provider.testConnection();
            result.put("success", true);
            result.put("databaseProductName", info.getDatabaseProductName());
            result.put("databaseProductVersion", info.getDatabaseProductVersion());
            result.put("driverName", info.getDriverName());
            result.put("resolvedDialect", info.getResolvedDialect() != null ? info.getResolvedDialect().name() : "AUTO");
            result.put("elapsedMs", System.currentTimeMillis() - start);
            return result;
        } catch (Throwable e) {
            result.put("success", false);
            result.put("errorMessage", friendlyJdbcError(e));
            result.put("elapsedMs", System.currentTimeMillis() - start);
            return result;
        }
    }

    public ParseResponse parse(ParseRequest req) {
        long start = System.currentTimeMillis();
        if (req == null || req.getSql() == null || req.getSql().trim().isEmpty()) {
            return ParseResponse.builder()
                    .success(false)
                    .errorMessage("SQL 不能为空")
                    .elapsedMs(System.currentTimeMillis() - start)
                    .build();
        }

        DatabaseType dbType = resolveDatabaseType(req.getEngine());
        if (dbType == null) {
            return ParseResponse.builder()
                    .success(false)
                    .errorMessage("不支持的引擎类型: " + req.getEngine())
                    .elapsedMs(System.currentTimeMillis() - start)
                    .build();
        }

        try {
            NextSqlParser parser = NextSqlParserFactory.getInstance(dbType);
            Environment env = buildEnvironment(dbType, req);

            boolean stdStrings = dbType == DatabaseType.HuaweiDWS || dbType == DatabaseType.Presto;
            List<String> rawStatements = SqlSplitter.split(req.getSql(), stdStrings);
            List<SqlLineageResult> results = parser.parse(req.getSql(), env);
            List<String> alignedSqls = alignStatementSqls(rawStatements, results, parser, env);

            List<ParseResponse.StatementResultDto> stmtDtos = new ArrayList<>(results.size());
            for (int i = 0; i < results.size(); i++) {
                SqlLineageResult res = results.get(i);
                String stmtSql = i < alignedSqls.size() ? alignedSqls.get(i) : "";
                stmtDtos.add(ParseResponse.StatementResultDto.builder()
                        .index(i + 1)
                        .sql(stmtSql)
                        .operatorType(res.getOperatorType() != null ? res.getOperatorType().name() : "SELECT")
                        .lineage(res)
                        .graph(LineageGraphBuilder.build(res))
                        .build());
            }

            GraphData mergedGraph = LineageGraphBuilder.buildMerged(results);
            return ParseResponse.builder()
                    .success(true)
                    .engine(dbType.name())
                    .elapsedMs(System.currentTimeMillis() - start)
                    .statements(stmtDtos)
                    .mergedGraph(mergedGraph)
                    .build();
        } catch (SqlParseException e) {
            return ParseResponse.builder()
                    .success(false)
                    .engine(dbType.name())
                    .elapsedMs(System.currentTimeMillis() - start)
                    .errorMessage(e.getMessage())
                    .errorLine(e.getLine() > 0 ? e.getLine() : null)
                    .errorColumn(e.getCharPositionInLine() >= 0 ? e.getCharPositionInLine() : null)
                    .build();
        } catch (Throwable e) {
            return ParseResponse.builder()
                    .success(false)
                    .engine(dbType.name())
                    .elapsedMs(System.currentTimeMillis() - start)
                    .errorMessage(e.getMessage() != null ? e.getMessage() : e.toString())
                    .build();
        }
    }

    private List<String> alignStatementSqls(
            List<String> rawStatements, List<SqlLineageResult> results,
            NextSqlParser parser, Environment env) {
        if (rawStatements.size() == results.size()) {
            return rawStatements;
        }
        // 当脚本包含 Spark / Hive 多路插入（单条 SQL 拆分为多个目标结果）时，逐条确定结果数以精准对齐原 SQL
        List<String> aligned = new ArrayList<>(results.size());
        for (String stmt : rawStatements) {
            try {
                Environment probeEnv = Environment.builder()
                        .databaseType(env.getDatabaseType())
                        .defaultCatalog(env.getDefaultCatalog())
                        .defaultDatabase(env.getDefaultDatabase())
                        .metadataProvider(env.getMetadataProvider())
                        .build();
                int branchCount = Math.max(1, parser.parse(stmt, probeEnv).size());
                for (int k = 0; k < branchCount; k++) {
                    aligned.add(stmt);
                }
            } catch (Exception ignored) {
                aligned.add(stmt);
            }
        }
        return aligned;
    }

    private Environment buildEnvironment(DatabaseType dbType, ParseRequest req) throws SQLException {
        String defaultCatalog = trimToNull(req.getDefaultCatalog());
        String defaultDatabase = trimToNull(req.getDefaultDatabase());

        List<MetadataProvider> providers = new ArrayList<>(3);

        // 1. JSON 手动表字段映射（最高优先级）
        if (req.getMetadata() != null && !req.getMetadata().isEmpty()) {
            providers.add(MetadataProvider.ofMap(req.getMetadata()));
        }

        // 2. CREATE TABLE DDL 建表语句手动注入
        String ddl = trimToNull(req.getDdlMetadata());
        if (ddl != null) {
            providers.add(MetadataProvider.ofDdl(ddl, defaultCatalog, defaultDatabase));
        }

        // 3. JDBC 数据源实时读取（缓存复用）
        JdbcConfigDto jdbcCfg = req.getJdbcConfig();
        if (jdbcCfg != null && jdbcCfg.isEnabled() && trimToNull(jdbcCfg.getUrl()) != null) {
            JdbcDriverLoader.loadDriversFromDirectory("./drivers");
            providers.add(getOrCreateJdbcProvider(dbType, jdbcCfg));
        }

        MetadataProvider combined = null;
        if (providers.size() == 1) {
            combined = providers.get(0);
        } else if (providers.size() > 1) {
            combined = MetadataProvider.composite(providers.toArray(new MetadataProvider[0]));
        }

        return Environment.builder()
                .databaseType(dbType)
                .defaultCatalog(defaultCatalog)
                .defaultDatabase(defaultDatabase)
                .metadataProvider(combined)
                .build();
    }

    private JdbcMetadataProvider getOrCreateJdbcProvider(DatabaseType dbType, JdbcConfigDto cfg) throws SQLException {
        JdbcMetadataDialect dialect = parseDialect(cfg.getDialect());
        String effectiveUrl = JdbcDriverLoader.resolveCompatibleJdbcUrl(cfg.getUrl());
        String driverClass = trimToNull(cfg.getDriverClassName());
        if (driverClass != null) {
            JdbcDriverLoader.ensureDriverLoaded(driverClass);
        }

        JdbcPoolKey key = new JdbcPoolKey(
                effectiveUrl,
                cfg.getUsername(),
                cfg.getPassword(),
                driverClass,
                dialect,
                dbType);

        synchronized (jdbcProviderPool) {
            JdbcMetadataProvider existing = jdbcProviderPool.get(key);
            if (existing != null) {
                return existing;
            }
        }

        JdbcMetadataProvider created = createJdbcProvider(dbType, cfg, true);
        synchronized (jdbcProviderPool) {
            JdbcMetadataProvider race = jdbcProviderPool.get(key);
            if (race != null) {
                return race;
            }
            jdbcProviderPool.put(key, created);
            return created;
        }
    }

    private JdbcMetadataProvider createJdbcProvider(
            DatabaseType dbType, JdbcConfigDto cfg, boolean enableCache) throws SQLException {
        String driverClass = trimToNull(cfg.getDriverClassName());
        if (driverClass != null) {
            JdbcDriverLoader.ensureDriverLoaded(driverClass);
        }
        String effectiveUrl = JdbcDriverLoader.resolveCompatibleJdbcUrl(cfg.getUrl());
        JdbcMetadataDialect dialect = parseDialect(cfg.getDialect());
        return MetadataProvider.jdbc(effectiveUrl, trimToNull(cfg.getUsername()), cfg.getPassword())
                .databaseType(dbType)
                .dialect(dialect)
                .cacheEnabled(enableCache)
                .failOnError(false)
                .build();
    }

    private JdbcMetadataDialect parseDialect(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return JdbcMetadataDialect.AUTO;
        }
        for (JdbcMetadataDialect d : JdbcMetadataDialect.values()) {
            if (d.name().equalsIgnoreCase(raw.trim())) {
                return d;
            }
        }
        return JdbcMetadataDialect.AUTO;
    }

    private String friendlyJdbcError(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String msg = root.getMessage() != null ? root.getMessage() : root.toString();
        if (msg.toLowerCase(Locale.ROOT).contains("no suitable driver")) {
            return msg + "（内置支持 PostgreSQL/Huawei DWS 与 MySQL/StarRocks；其他引擎驱动可将 Jar 包放入运行目录 ./drivers 下）";
        }
        return msg;
    }

    private DatabaseType resolveDatabaseType(String engine) {
        if (engine == null || engine.trim().isEmpty()) {
            return null;
        }
        for (DatabaseType type : DatabaseType.values()) {
            if (type.name().equalsIgnoreCase(engine.trim())) {
                return type;
            }
        }
        return null;
    }

    private String trimToNull(String val) {
        if (val == null || val.trim().isEmpty()) {
            return null;
        }
        return val.trim();
    }

    private String displayName(DatabaseType type) {
        switch (type) {
            case Spark:
                return "Apache Spark SQL";
            case Presto:
                return "Presto / Trino";
            case StarRocks:
                return "StarRocks";
            case Hive:
                return "Apache Hive";
            case HuaweiDWS:
                return "Huawei DWS (GaussDB)";
            default:
                return type.name();
        }
    }

    private List<Map<String, String>> sampleSqls(DatabaseType type) {
        List<Map<String, String>> samples = new ArrayList<>();
        switch (type) {
            case HuaweiDWS:
                samples.add(sample("CTE + INSERT 汇总血缘",
                        "WITH valid_orders AS (\n" +
                                "    SELECT user_id, pay_amount::numeric(18, 2) AS amt, region\n" +
                                "    FROM ods.dws_orders\n" +
                                "    WHERE status = 'PAID' AND region ILIKE 'CN%'\n" +
                                ")\n" +
                                "INSERT INTO dws.user_pay_summary (uid, full_name, total_amt)\n" +
                                "SELECT u.id,\n" +
                                "       u.first_name || '_' || u.last_name AS full_name,\n" +
                                "       COALESCE(SUM(o.amt), 0)::numeric(18, 2) AS total_amt\n" +
                                "FROM dim.dws_users u\n" +
                                "LEFT JOIN valid_orders o ON u.id = o.user_id\n" +
                                "GROUP BY u.id, u.first_name, u.last_name\n" +
                                "HAVING SUM(o.amt) > 100;"));
                samples.add(sample("MPP CTAS + 窗口函数",
                        "CREATE TABLE IF NOT EXISTS dws.order_rank\n" +
                                "WITH (ORIENTATION = COLUMN, COMPRESSION = MIDDLE)\n" +
                                "DISTRIBUTE BY HASH(user_id)\n" +
                                "AS\n" +
                                "SELECT o.user_id,\n" +
                                "       o.order_id,\n" +
                                "       ROW_NUMBER() OVER (PARTITION BY o.user_id ORDER BY o.amount DESC) AS rn\n" +
                                "FROM ods.orders o\n" +
                                "WHERE o.dt >= DATE '2026-01-01';"));
                samples.add(sample("多语句 + 增量物化视图穿透",
                        "SET CURRENT_SCHEMA = ads;\n" +
                                "CREATE INCREMENTAL MATERIALIZED VIEW mv_user_orders\n" +
                                "DISTRIBUTE BY HASH(user_id)\n" +
                                "AS\n" +
                                "SELECT user_id, SUM(amount) AS total_amt\n" +
                                "FROM ods.orders\n" +
                                "GROUP BY user_id;\n" +
                                "INSERT INTO rpt_user_orders\n" +
                                "SELECT user_id, total_amt FROM mv_user_orders WHERE total_amt > 500;"));
                samples.add(sample("MERGE INTO 增量合并",
                        "MERGE INTO dwd.account_balance t\n" +
                                "USING (\n" +
                                "    SELECT acct_id, delta_amt, update_dt FROM ods.account_delta WHERE valid = true\n" +
                                ") s\n" +
                                "ON (t.acct_id = s.acct_id)\n" +
                                "WHEN MATCHED THEN\n" +
                                "    UPDATE SET t.balance = t.balance + s.delta_amt, t.last_dt = s.update_dt\n" +
                                "WHEN NOT MATCHED THEN\n" +
                                "    INSERT (acct_id, balance, last_dt)\n" +
                                "    VALUES (s.acct_id, s.delta_amt, s.update_dt);"));
                break;
            case Spark:
                samples.add(sample("CTE + JOIN + INSERT OVERWRITE",
                        "WITH cte_order AS (\n" +
                                "    SELECT user_id, SUM(amount) AS total_amt\n" +
                                "    FROM ods.orders\n" +
                                "    WHERE dt = '2026-12-01'\n" +
                                "    GROUP BY user_id\n" +
                                ")\n" +
                                "INSERT OVERWRITE TABLE dws.user_report\n" +
                                "SELECT u.id AS uid,\n" +
                                "       u.name AS user_name,\n" +
                                "       COALESCE(c.total_amt, 0) AS final_amt\n" +
                                "FROM dim.users u\n" +
                                "LEFT JOIN cte_order c ON u.id = c.user_id;"));
                samples.add(sample("多语句 + 视图穿透",
                        "USE ads;\n" +
                                "CREATE VIEW v_user_orders AS\n" +
                                "SELECT user_id, SUM(amount) AS amt FROM ods.orders GROUP BY user_id;\n" +
                                "INSERT INTO rpt_user\n" +
                                "SELECT user_id, amt FROM v_user_orders WHERE amt > 100;"));
                break;
            case Hive:
                samples.add(sample("CTE + 分区写入",
                        "WITH order_agg AS (\n" +
                                "    SELECT user_id, SUM(pay_amt) AS total_pay\n" +
                                "    FROM ods.orders\n" +
                                "    WHERE dt = '2026-12-01'\n" +
                                "    GROUP BY user_id\n" +
                                ")\n" +
                                "INSERT OVERWRITE TABLE dws.user_pay_report PARTITION (dt = '2026-12-01')\n" +
                                "SELECT u.id AS uid,\n" +
                                "       COALESCE(o.total_pay, 0) AS final_amt\n" +
                                "FROM dim.users u\n" +
                                "LEFT JOIN order_agg o ON u.id = o.user_id;"));
                break;
            case StarRocks:
                samples.add(sample("CTE + JOIN + INSERT",
                        "INSERT INTO dws.user_order_stats (uid, total_pay)\n" +
                                "WITH valid_orders AS (\n" +
                                "    SELECT user_id, pay_amount\n" +
                                "    FROM ods.sr_orders\n" +
                                "    WHERE status = 1\n" +
                                ")\n" +
                                "SELECT u.id, SUM(o.pay_amount)\n" +
                                "FROM dim.sr_users u\n" +
                                "JOIN valid_orders o ON u.id = o.user_id\n" +
                                "GROUP BY u.id;"));
                samples.add(sample("多语句 + 物化视图穿透",
                        "USE ads;\n" +
                                "CREATE MATERIALIZED VIEW mv_user_summary AS\n" +
                                "SELECT user_id, COUNT(*) AS order_cnt, SUM(amount) AS total_amt\n" +
                                "FROM ods.orders\n" +
                                "GROUP BY user_id;\n" +
                                "INSERT INTO rpt_final\n" +
                                "SELECT user_id, total_amt FROM mv_user_summary WHERE order_cnt > 5;"));
                break;
            case Presto:
                samples.add(sample("跨 Catalog 汇总写入",
                        "INSERT INTO hive.dws.region_report (region_name, sales_amt)\n" +
                                "SELECT r.name AS region_name,\n" +
                                "       SUM(o.amount) AS sales_amt\n" +
                                "FROM hive.ods.orders o\n" +
                                "JOIN mysql.dim.regions r ON o.region_id = r.id\n" +
                                "WHERE o.status = 'DONE'\n" +
                                "GROUP BY r.name;"));
                break;
            default:
                break;
        }
        return samples;
    }

    private Map<String, String> sample(String title, String sql) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("title", title);
        m.put("sql", sql);
        return m;
    }

    private void writeJson(HttpExchange exchange, int status, Object payload) throws IOException {
        byte[] bytes = objectMapper.writeValueAsBytes(payload);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    public static class JdbcTestRequestDto extends JdbcConfigDto {
        private String engine;

        public String getEngine() {
            return engine;
        }

        public void setEngine(String engine) {
            this.engine = engine;
        }
    }

    private static final class JdbcPoolKey {
        final String url;
        final String username;
        final String password;
        final String driverClassName;
        final JdbcMetadataDialect dialect;
        final DatabaseType databaseType;

        JdbcPoolKey(String url, String username, String password,
                    String driverClassName, JdbcMetadataDialect dialect, DatabaseType databaseType) {
            this.url = url;
            this.username = username;
            this.password = password;
            this.driverClassName = driverClassName;
            this.dialect = dialect;
            this.databaseType = databaseType;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof JdbcPoolKey)) return false;
            JdbcPoolKey that = (JdbcPoolKey) o;
            return Objects.equals(url, that.url)
                    && Objects.equals(username, that.username)
                    && Objects.equals(password, that.password)
                    && Objects.equals(driverClassName, that.driverClassName)
                    && dialect == that.dialect
                    && databaseType == that.databaseType;
        }

        @Override
        public int hashCode() {
            return Objects.hash(url, username, password, driverClassName, dialect, databaseType);
        }
    }
}
