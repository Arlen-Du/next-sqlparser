package com.arlenet.sqlparser.web;

import com.arlenet.sqlparser.web.dto.GraphData;
import com.arlenet.sqlparser.web.dto.JdbcConfigDto;
import com.arlenet.sqlparser.web.dto.ParseRequest;
import com.arlenet.sqlparser.web.dto.ParseResponse;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * next-sqlparser-web HTTP API 与图谱构建单元测试
 */
public class LineageWebServerTest {

    private static HttpServer server;
    private static String baseUrl;
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @BeforeAll
    static void startServer() throws Exception {
        server = SqlParserWebApplication.start(0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testGetEnginesAndStaticAssets() throws Exception {
        String json = httpGet(baseUrl + "/api/engines");
        List<Map<String, Object>> engines = MAPPER.readValue(json, List.class);
        assertEquals(5, engines.size());
        List<String> ids = engines.stream().map(e -> String.valueOf(e.get("id"))).collect(Collectors.toList());
        assertTrue(ids.containsAll(Arrays.asList("Spark", "Presto", "StarRocks", "Hive", "HuaweiDWS")));

        String html = httpGet(baseUrl + "/");
        assertTrue(html.contains("Next-SqlParser"));
        assertTrue(html.contains("exportPngBtn"));
        assertTrue(html.contains("exportJsonBtn"));

        Map<String, Object> info = MAPPER.readValue(httpGet(baseUrl + "/api/info"), Map.class);
        assertEquals("next-sqlparser", info.get("name"));
        assertNotNull(info.get("version"));
        assertFalse(String.valueOf(info.get("version")).trim().isEmpty());
    }

    @Test
    public void testParseHuaweiDwsMultiStatementGraph() throws Exception {
        ParseRequest req = new ParseRequest();
        req.setEngine("HuaweiDWS");
        req.setSql("SET CURRENT_SCHEMA = ads;\n" +
                "CREATE INCREMENTAL MATERIALIZED VIEW mv_orders AS\n" +
                "SELECT user_id, SUM(amount) AS total_amt FROM ods.orders GROUP BY user_id;\n" +
                "INSERT INTO rpt_user SELECT user_id, total_amt FROM mv_orders WHERE total_amt > 100;");

        String respJson = httpPost(baseUrl + "/api/parse", MAPPER.writeValueAsString(req));
        ParseResponse resp = MAPPER.readValue(respJson, ParseResponse.class);

        assertTrue(resp.isSuccess(), resp.getErrorMessage());
        assertEquals("HuaweiDWS", resp.getEngine());
        assertEquals(3, resp.getStatements().size());

        GraphData graph = resp.getMergedGraph();
        assertNotNull(graph);
        assertTrue(graph.getNodes().size() >= 3);
        assertFalse(graph.getColumnEdges().isEmpty());
        assertTrue(graph.getColumnEdges().stream()
                .anyMatch(e -> "ods.orders.amount".equals(e.getSourceId())
                        && "ads.rpt_user.total_amt".equals(e.getTargetId())));
    }

    @Test
    public void testParseWithMetadataAndSyntaxError() throws Exception {
        ParseRequest req = new ParseRequest();
        req.setEngine("HuaweiDWS");
        req.setDefaultDatabase("ods");
        req.setMetadata(Collections.singletonMap("ods.users", Arrays.asList("id", "name")));
        req.setSql("INSERT INTO dws.users_bak SELECT * FROM users");

        ParseResponse resp = MAPPER.readValue(httpPost(baseUrl + "/api/parse", MAPPER.writeValueAsString(req)), ParseResponse.class);
        assertTrue(resp.isSuccess(), resp.getErrorMessage());
        assertEquals(2, resp.getMergedGraph().getColumnEdges().size());

        ParseRequest badReq = new ParseRequest();
        badReq.setEngine("HuaweiDWS");
        badReq.setSql("SELECT * FORM ods.users");
        ParseResponse badResp = MAPPER.readValue(httpPost(baseUrl + "/api/parse", MAPPER.writeValueAsString(badReq)), ParseResponse.class);
        assertFalse(badResp.isSuccess());
        assertNotNull(badResp.getErrorMessage());

        // 跨语句大小写不一致的表名应合并为同一个图节点
        ParseRequest caseReq = new ParseRequest();
        caseReq.setEngine("HuaweiDWS");
        caseReq.setSql("CREATE TABLE DWS.MID_A AS SELECT id FROM ODS.SRC;\n" +
                "INSERT INTO ads.final_b SELECT id FROM dws.mid_a;");
        ParseResponse caseResp = MAPPER.readValue(httpPost(baseUrl + "/api/parse", MAPPER.writeValueAsString(caseReq)), ParseResponse.class);
        assertTrue(caseResp.isSuccess());
        assertEquals(3, caseResp.getMergedGraph().getNodes().size());
        assertTrue(caseResp.getMergedGraph().getNodes().stream()
                .anyMatch(n -> "dws.mid_a".equals(n.getId()) && "DWS.MID_A".equals(n.getLabel())));
        assertTrue(caseResp.getMergedGraph().getColumnEdges().stream()
                .anyMatch(e -> "dws.mid_a.id".equals(e.getSourceId())
                        && "ads.final_b.id".equals(e.getTargetId())));

        // 纯 SELECT 查询的虚拟结果节点 role 应为 RESULT（而非 TARGET）
        ParseRequest selectReq = new ParseRequest();
        selectReq.setEngine("HuaweiDWS");
        selectReq.setSql("SELECT id, amount * 2 FROM ods.orders");
        ParseResponse selectResp = MAPPER.readValue(httpPost(baseUrl + "/api/parse", MAPPER.writeValueAsString(selectReq)), ParseResponse.class);
        assertTrue(selectResp.isSuccess());
        assertTrue(selectResp.getMergedGraph().getNodes().stream()
                .anyMatch(n -> "RESULT".equals(n.getRole())));

        // Spark 多路插入 + 后续语句：语句 SQL 文本对齐不串位
        ParseRequest multiInsReq = new ParseRequest();
        multiInsReq.setEngine("Spark");
        multiInsReq.setSql("FROM ods.src s INSERT INTO dws.a SELECT s.x INSERT INTO dws.b SELECT s.y;\n" +
                "INSERT INTO ads.c SELECT x FROM dws.a;");
        ParseResponse multiInsResp = MAPPER.readValue(httpPost(baseUrl + "/api/parse", MAPPER.writeValueAsString(multiInsReq)), ParseResponse.class);
        assertTrue(multiInsResp.isSuccess(), multiInsResp.getErrorMessage());
        assertEquals(3, multiInsResp.getStatements().size());
        assertTrue(multiInsResp.getStatements().get(0).getSql().startsWith("FROM ods.src"));
        assertTrue(multiInsResp.getStatements().get(1).getSql().startsWith("FROM ods.src"));
        assertTrue(multiInsResp.getStatements().get(2).getSql().startsWith("INSERT INTO ads.c"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testDdlMetadataAndJdbcEndpointsEndToEnd() throws Exception {
        String dbName = "web_jdbc_" + UUID.randomUUID().toString().replace("-", "");
        String jdbcUrl = "jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1";

        try (Connection conn = DriverManager.getConnection(jdbcUrl, "sa", "");
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE SCHEMA ods");
            stmt.execute("CREATE TABLE ods.jdbc_orders (order_id BIGINT, user_id BIGINT, amount DECIMAL(18,2))");
        }

        // 1. 测试 /api/metadata/test-jdbc 成功与失败响应
        Map<String, Object> testPayload = new LinkedHashMap<>();
        testPayload.put("engine", "HuaweiDWS");
        testPayload.put("url", jdbcUrl);
        testPayload.put("username", "sa");
        testPayload.put("password", "");
        Map<String, Object> testResp = MAPPER.readValue(
                httpPost(baseUrl + "/api/metadata/test-jdbc", MAPPER.writeValueAsString(testPayload)), Map.class);
        assertEquals(Boolean.TRUE, testResp.get("success"));
        assertEquals("H2", testResp.get("databaseProductName"));

        Map<String, Object> badJdbcPayload = new LinkedHashMap<>();
        badJdbcPayload.put("engine", "HuaweiDWS");
        badJdbcPayload.put("url", "jdbc:unknown_vendor://127.0.0.1:9999/db");
        Map<String, Object> badJdbcResp = MAPPER.readValue(
                httpPost(baseUrl + "/api/metadata/test-jdbc", MAPPER.writeValueAsString(badJdbcPayload)), Map.class);
        assertEquals(Boolean.FALSE, badJdbcResp.get("success"));
        assertTrue(String.valueOf(badJdbcResp.get("errorMessage")).contains("./drivers"));

        // 2. 测试 JSON > DDL > JDBC 组合叠加解析 SELECT * 与无列名 INSERT
        JdbcConfigDto jdbcCfg = new JdbcConfigDto();
        jdbcCfg.setEnabled(true);
        jdbcCfg.setUrl(jdbcUrl);
        jdbcCfg.setUsername("sa");
        jdbcCfg.setPassword("");

        ParseRequest req = new ParseRequest();
        req.setEngine("HuaweiDWS");
        req.setDdlMetadata("CREATE TABLE dws.target_summary (oid BIGINT, uid BIGINT, pay_amt DECIMAL(18,2));");
        req.setJdbcConfig(jdbcCfg);
        req.setSql("INSERT INTO dws.target_summary SELECT * FROM ods.jdbc_orders");

        ParseResponse resp = MAPPER.readValue(
                httpPost(baseUrl + "/api/parse", MAPPER.writeValueAsString(req)), ParseResponse.class);
        assertTrue(resp.isSuccess(), resp.getErrorMessage());
        assertEquals(3, resp.getMergedGraph().getColumnEdges().size());
        assertTrue(resp.getMergedGraph().getColumnEdges().stream()
                .anyMatch(e -> "ods.jdbc_orders.order_id".equalsIgnoreCase(e.getSourceId())
                        && "dws.target_summary.oid".equalsIgnoreCase(e.getTargetId())));

        // 3. 测试 /api/metadata/clear-cache
        Map<String, Object> clearResp = MAPPER.readValue(
                httpPost(baseUrl + "/api/metadata/clear-cache", "{}"), Map.class);
        assertEquals(Boolean.TRUE, clearResp.get("success"));
    }

    private String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(5000);
        conn.setRequestMethod("GET");
        assertEquals(200, conn.getResponseCode());
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            return br.lines().collect(Collectors.joining("\n"));
        }
    }

    private String httpPost(String urlStr, String body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(5000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        try (OutputStream os = conn.getOutputStream()) {
            os.write(body.getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(200, conn.getResponseCode());
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            return br.lines().collect(Collectors.joining("\n"));
        }
    }
}
