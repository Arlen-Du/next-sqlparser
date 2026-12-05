package com.arlenet.sqlparser.test;

import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.api.NextSqlParserFactory;
import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.data.ColumnInfo;
import com.arlenet.sqlparser.data.ColumnLineage;
import com.arlenet.sqlparser.data.SqlLineageResult;
import com.arlenet.sqlparser.enums.ConditionType;
import com.arlenet.sqlparser.enums.DatabaseType;
import com.arlenet.sqlparser.enums.OperatorType;
import com.arlenet.sqlparser.exception.SqlParseException;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Huawei DWS (GaussDB(DWS)) SQL 表血缘、字段血缘、MPP DDL/DML、多语句脚本及异常单元测试
 */
public class HuaweiDwsSqlLineageTest {

    private NextSqlParser getParser() {
        return NextSqlParserFactory.getInstance(DatabaseType.HuaweiDWS);
    }

    @Test
    public void testDwsCteWithInsertAndPgOperators() {
        String sql = "WITH valid_orders AS (\n" +
                "    SELECT user_id, pay_amount::numeric(18, 2) AS amt, region\n" +
                "    FROM ods.dws_orders\n" +
                "    WHERE status = 'PAID' AND region ILIKE 'CN%'\n" +
                ")\n" +
                "INSERT INTO \"dws\".\"user_pay_summary\" (uid, full_name, total_amt)\n" +
                "SELECT u.id,\n" +
                "       u.first_name || '_' || u.last_name AS full_name,\n" +
                "       COALESCE(SUM(o.amt), 0)::numeric(18, 2) AS total_amt\n" +
                "FROM dim.dws_users u\n" +
                "LEFT JOIN valid_orders o ON u.id = o.user_id\n" +
                "GROUP BY u.id, u.first_name, u.last_name\n" +
                "HAVING SUM(o.amt) > 100\n" +
                "ORDER BY total_amt DESC";

        SqlLineageResult result = getParser().parseLineage(sql);

        assertEquals(OperatorType.INSERT, result.getOperatorType());
        assertEquals("dws.user_pay_summary", result.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(2, result.getTableLineage().getSourceTables().size());

        assertEquals(3, result.getColumnLineages().size());

        ColumnLineage col0 = result.getColumnLineages().get(0);
        assertEquals("dws.user_pay_summary.uid", col0.getTargetColumn().getFullColumnName());
        assertEquals(Collections.singleton("dim.dws_users.id"),
                col0.getSourceColumns().stream().map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        ColumnLineage col1 = result.getColumnLineages().get(1);
        assertEquals("dws.user_pay_summary.full_name", col1.getTargetColumn().getFullColumnName());
        assertEquals(new HashSet<>(Arrays.asList("dim.dws_users.first_name", "dim.dws_users.last_name")),
                col1.getSourceColumns().stream().map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        ColumnLineage col2 = result.getColumnLineages().get(2);
        assertEquals("dws.user_pay_summary.total_amt", col2.getTargetColumn().getFullColumnName());
        assertEquals(Collections.singleton("ods.dws_orders.pay_amount"),
                col2.getSourceColumns().stream().map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        Set<String> joinCols = result.getConditionColumnsByType(ConditionType.JOIN_ON).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(new HashSet<>(Arrays.asList("dim.dws_users.id", "ods.dws_orders.user_id")), joinCols);

        Set<String> whereCols = result.getConditionColumnsByType(ConditionType.WHERE).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(new HashSet<>(Arrays.asList("ods.dws_orders.status", "ods.dws_orders.region")), whereCols);

        Set<String> havingCols = result.getConditionColumnsByType(ConditionType.HAVING).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(Collections.singleton("ods.dws_orders.pay_amount"), havingCols);
    }

    @Test
    public void testDwsCreateTableAsWithDistributeAndWindow() {
        String sql = "CREATE TABLE IF NOT EXISTS dws.order_rank\n" +
                "WITH (ORIENTATION = COLUMN, COMPRESSION = MIDDLE)\n" +
                "DISTRIBUTE BY HASH(user_id)\n" +
                "AS\n" +
                "SELECT o.user_id,\n" +
                "       o.order_id,\n" +
                "       ROW_NUMBER() OVER (PARTITION BY o.user_id ORDER BY o.amount DESC) AS rn\n" +
                "FROM ods.orders o\n" +
                "WHERE o.dt >= DATE '2026-01-01'";

        SqlLineageResult result = getParser().parseLineage(sql);

        assertEquals(OperatorType.CREATE_TABLE_AS_SELECT, result.getOperatorType());
        assertEquals("dws.order_rank", result.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(1, result.getTableLineage().getSourceTables().size());
        assertEquals(3, result.getColumnLineages().size());

        ColumnLineage rnCol = result.getColumnLineages().get(2);
        assertEquals("dws.order_rank.rn", rnCol.getTargetColumn().getFullColumnName());
        assertEquals(new HashSet<>(Arrays.asList("ods.orders.user_id", "ods.orders.amount")),
                rnCol.getSourceColumns().stream().map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));
    }

    @Test
    public void testDwsMergeInto() {
        String sql = "MERGE INTO dwd.account_balance t\n" +
                "USING (\n" +
                "    SELECT acct_id, delta_amt, update_dt FROM ods.account_delta WHERE valid = true\n" +
                ") s\n" +
                "ON (t.acct_id = s.acct_id)\n" +
                "WHEN MATCHED THEN\n" +
                "    UPDATE SET t.balance = t.balance + s.delta_amt, t.last_dt = s.update_dt\n" +
                "WHEN NOT MATCHED THEN\n" +
                "    INSERT (acct_id, balance, last_dt)\n" +
                "    VALUES (s.acct_id, s.delta_amt, s.update_dt)";

        SqlLineageResult result = getParser().parseLineage(sql);

        assertEquals(OperatorType.MERGE, result.getOperatorType());
        assertEquals("dwd.account_balance", result.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(Collections.singleton("ods.account_delta"),
                result.getTableLineage().getSourceTables().stream()
                        .map(t -> t.getFullTableName())
                        .collect(Collectors.toSet()));

        ColumnLineage balanceLineage = result.getColumnLineages().stream()
                .filter(c -> "balance".equals(c.getTargetColumn().getColumnName()))
                .findFirst()
                .orElseThrow(AssertionError::new);
        assertEquals(new HashSet<>(Arrays.asList("dwd.account_balance.balance", "ods.account_delta.delta_amt")),
                balanceLineage.getSourceColumns().stream().map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        Set<String> joinCols = result.getConditionColumnsByType(ConditionType.JOIN_ON).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(new HashSet<>(Arrays.asList("dwd.account_balance.acct_id", "ods.account_delta.acct_id")), joinCols);
    }

    @Test
    public void testDwsUpdateFromAndDeleteUsing() {
        String updateSql = "UPDATE dwd.users u\n" +
                "SET level = s.new_level, score = u.score + s.bonus\n" +
                "FROM ods.user_upgrade s\n" +
                "WHERE u.user_id = s.user_id AND s.active = true";

        SqlLineageResult updateRes = getParser().parseLineage(updateSql);
        assertEquals(OperatorType.UPDATE, updateRes.getOperatorType());
        assertEquals("dwd.users", updateRes.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(2, updateRes.getColumnLineages().size());
        assertEquals(Collections.singleton("ods.user_upgrade.new_level"),
                updateRes.getColumnLineages().get(0).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName)
                        .collect(Collectors.toSet()));

        String deleteSql = "DELETE FROM dwd.orders o\n" +
                "USING ods.cancelled_orders c\n" +
                "WHERE o.order_id = c.order_id";

        SqlLineageResult deleteRes = getParser().parseLineage(deleteSql);
        assertEquals(OperatorType.DELETE, deleteRes.getOperatorType());
        assertEquals("dwd.orders", deleteRes.getTableLineage().getTargetTable().getFullTableName());
        Set<String> whereCols = deleteRes.getConditionColumnsByType(ConditionType.WHERE).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(new HashSet<>(Arrays.asList("dwd.orders.order_id", "ods.cancelled_orders.order_id")), whereCols);
    }

    @Test
    public void testDwsUnionAllAndLateralUnnest() {
        String sql = "SELECT u.user_id, t.tag_val\n" +
                "FROM ods.user_tags u\n" +
                "CROSS JOIN LATERAL UNNEST(u.tags) AS t(tag_val)\n" +
                "UNION ALL\n" +
                "SELECT m.uid, m.tag_name\n" +
                "FROM ods.manual_tags m";

        SqlLineageResult result = getParser().parseLineage(sql);

        assertEquals(OperatorType.SELECT, result.getOperatorType());
        assertEquals(2, result.getColumnLineages().size());
        assertEquals(new HashSet<>(Arrays.asList("ods.user_tags.tags", "ods.manual_tags.tag_name")),
                result.getColumnLineages().get(1).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName)
                        .collect(Collectors.toSet()));
    }

    @Test
    public void testDwsMultiStatementScriptWithSetSchemaAndMaterializedView() {
        String script = "SET CURRENT_SCHEMA = ads;\n" +
                "CREATE INCREMENTAL MATERIALIZED VIEW mv_user_orders\n" +
                "DISTRIBUTE BY HASH(user_id)\n" +
                "AS\n" +
                "SELECT user_id, SUM(amount) AS total_amt\n" +
                "FROM ods.orders\n" +
                "GROUP BY user_id;\n" +
                "INSERT INTO rpt_user_orders\n" +
                "SELECT user_id, total_amt FROM mv_user_orders WHERE total_amt > 500;";

        List<SqlLineageResult> results = getParser().parseLineages(script);
        assertEquals(3, results.size());

        SqlLineageResult insertRes = results.get(2);
        assertEquals(OperatorType.INSERT, insertRes.getOperatorType());
        assertEquals("ads.rpt_user_orders", insertRes.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(2, insertRes.getColumnLineages().size());
        assertEquals(Collections.singleton("ods.orders.amount"),
                insertRes.getColumnLineages().get(1).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName)
                        .collect(Collectors.toSet()));
    }

    @Test
    public void testDwsSelectStarWithMetadataProvider() {
        Environment env = Environment.builder()
                .databaseType(DatabaseType.HuaweiDWS)
                .defaultDatabase("ods")
                .metadataProvider((catalog, database, table) -> {
                    if ("users".equalsIgnoreCase(table)) {
                        return Arrays.asList("id", "username", "email");
                    }
                    return Collections.emptyList();
                })
                .build();

        SqlLineageResult result = getParser().parseLineage("INSERT INTO dws.users_bak SELECT * FROM users", env);
        assertEquals("dws.users_bak", result.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(3, result.getColumnLineages().size());
        assertEquals("dws.users_bak.email", result.getColumnLineages().get(2).getTargetColumn().getFullColumnName());
        assertEquals(Collections.singleton("ods.users.email"),
                result.getColumnLineages().get(2).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName)
                        .collect(Collectors.toSet()));
    }

    @Test
    public void testDwsSyntaxErrorThrowsSqlParseException() {
        String badSql = "SELECT * FORM ods.orders";
        SqlParseException ex = assertThrows(SqlParseException.class, () -> getParser().parseLineage(badSql));
        assertTrue(ex.getMessage() != null && !ex.getMessage().isEmpty());
    }

    @Test
    public void testDwsRegressionBugsFixed() {
        Environment metaEnv = Environment.builder()
                .databaseType(DatabaseType.HuaweiDWS)
                .metadataProvider((c, d, t) -> "users".equalsIgnoreCase(t)
                        ? Arrays.asList("id", "name", "level", "score")
                        : Collections.emptyList())
                .build();

        // 1. UPDATE 注入元数据时目标列名不被位置错位覆盖
        SqlLineageResult upd = getParser().parseLineage(
                "UPDATE dwd.users SET level = s.lv, score = s.sc FROM ods.up s WHERE users.id = s.id", metaEnv);
        assertEquals("dwd.users.level", upd.getColumnLineages().get(0).getTargetColumn().getFullColumnName());
        assertEquals("dwd.users.score", upd.getColumnLineages().get(1).getTargetColumn().getFullColumnName());

        // 2. LEFT() / RIGHT() 函数、COLLATE、INTERVAL '1' DAY
        SqlLineageResult funcs = getParser().parseLineage(
                "SELECT left(name, 3) AS p1, right(code, 4) AS p2, name COLLATE \"C\" AS n, dt + INTERVAL '1' DAY AS d FROM ods.users");
        assertEquals(4, funcs.getColumnLineages().size());
        assertEquals(Collections.singleton("ods.users.name"),
                funcs.getColumnLineages().get(0).getSourceColumns().stream().map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        // 3. WITH RECURSIVE 不将自身误判为物理表
        SqlLineageResult rec = getParser().parseLineage(
                "WITH RECURSIVE r(id, pid) AS (" +
                        "SELECT id, pid FROM ods.tree WHERE pid IS NULL " +
                        "UNION ALL " +
                        "SELECT t.id, t.pid FROM ods.tree t JOIN r ON t.pid = r.id" +
                        ") INSERT INTO dws.tree_flat SELECT id, pid FROM r");
        assertEquals(Collections.singleton("ods.tree"),
                rec.getTableLineage().getSourceTables().stream().map(t -> t.getFullTableName()).collect(Collectors.toSet()));

        // 4. SET search_path TO "$user", ads 跳过 "$user"
        List<SqlLineageResult> sp = getParser().parseLineages(
                "SET search_path TO \"$user\", ads; INSERT INTO rpt SELECT id FROM ods.users;");
        assertEquals("ads.rpt", sp.get(1).getTableLineage().getTargetTable().getFullTableName());

        // 5. $$...$$ 含分号与标准单引号内反斜杠不被误切分
        List<SqlLineageResult> strs = getParser().parseLineages(
                "SELECT $$a;b$$ AS p, 'C:\\temp\\' AS path, id FROM ods.users; INSERT INTO dws.x SELECT id FROM ods.y;");
        assertEquals(2, strs.size());
        assertEquals("dws.x", strs.get(1).getTableLineage().getTargetTable().getFullTableName());

        // 6. INSERT INTO t(a, b) SELECT * FROM s 无元数据时展开全部目标列
        SqlLineageResult starIns = getParser().parseLineage("INSERT INTO t (a, b) SELECT * FROM s");
        assertEquals(2, starIns.getColumnLineages().size());
        assertEquals("t.b", starIns.getColumnLineages().get(1).getTargetColumn().getFullColumnName());
        assertEquals(Collections.singleton("s.b"),
                starIns.getColumnLineages().get(1).getSourceColumns().stream().map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        // 7. MERGE 无列名 INSERT VALUES 使用元数据还原列名并与 UPDATE 合并
        SqlLineageResult merge = getParser().parseLineage(
                "MERGE INTO dwd.users t USING ods.u s ON t.id = s.id " +
                        "WHEN MATCHED THEN UPDATE SET name = s.name " +
                        "WHEN NOT MATCHED THEN INSERT VALUES (s.id, s.name, s.lv, s.sc)", metaEnv);
        assertEquals(4, merge.getColumnLineages().size());
        Set<String> mergeTargetCols = merge.getColumnLineages().stream()
                .map(c -> c.getTargetColumn().getColumnName()).collect(Collectors.toSet());
        assertEquals(new HashSet<>(Arrays.asList("id", "name", "level", "score")), mergeTargetCols);

        // 8. 多表 JOIN USING 后再 JOIN 第三张表，USING 列不误归属到第三张表
        SqlLineageResult usingRes = getParser().parseLineage(
                "SELECT id, a.x, b.y FROM ods.a a JOIN ods.b b USING (id) JOIN ods.c c ON c.k = a.k");
        assertEquals(new HashSet<>(Arrays.asList("ods.a.id", "ods.b.id")),
                usingRes.getColumnLineages().get(0).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        Environment usingMetaEnv = Environment.builder()
                .databaseType(DatabaseType.HuaweiDWS)
                .metadataProvider((c, d, t) -> Arrays.asList("id", "k", "x"))
                .build();
        SqlLineageResult usingWithMetadata = getParser().parseLineage(
                "SELECT id FROM ods.a a JOIN ods.b b USING (id) JOIN ods.c c ON c.k = a.k", usingMetaEnv);
        assertEquals(new HashSet<>(Arrays.asList("ods.a.id", "ods.b.id")),
                usingWithMetadata.getColumnLineages().get(0).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        // 9. 命名 WINDOW w AS (PARTITION BY ... ORDER BY ...) 窗口字段血缘不丢失
        SqlLineageResult winRes = getParser().parseLineage(
                "SELECT SUM(amt) OVER w AS s FROM ods.o WINDOW w AS (PARTITION BY uid ORDER BY dt)");
        assertEquals(new HashSet<>(Arrays.asList("ods.o.amt", "ods.o.uid", "ods.o.dt")),
                winRes.getColumnLineages().get(0).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        // 10. 复合表达式无别名时不误推断为内部列名
        SqlLineageResult exprNameRes = getParser().parseLineage(
                "SELECT o.amount * 2, SUM(o.pay_amt) FROM ods.orders o");
        assertEquals("o.amount * 2", exprNameRes.getColumnLineages().get(0).getTargetColumn().getColumnName());
        assertEquals("SUM(o.pay_amt)", exprNameRes.getColumnLineages().get(1).getTargetColumn().getColumnName());

        // 11. INSERT ... ON CONFLICT (...) DO UPDATE SET ... 提取冲突更新分支字段血缘与条件
        SqlLineageResult upsertRes = getParser().parseLineage(
                "INSERT INTO dwd.users (id, score) SELECT id, delta FROM ods.u " +
                        "ON CONFLICT (id) DO UPDATE SET score = dwd.users.score + EXCLUDED.score WHERE dwd.users.active = true");
        assertEquals(new HashSet<>(Arrays.asList("ods.u.delta", "dwd.users.score")),
                upsertRes.getColumnLineages().get(1).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));
        assertEquals(Collections.singleton("dwd.users.active"),
                upsertRes.getConditionColumnsByType(ConditionType.WHERE).stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        // 12. 单表查询 HAVING / ORDER BY 引用 SELECT 别名不误解析为不存在的物理列
        SqlLineageResult singleAliasRes = getParser().parseLineage(
                "SELECT user_id, SUM(amount) AS total_amt FROM ods.orders GROUP BY user_id HAVING total_amt > 100 ORDER BY total_amt DESC");
        assertEquals(Collections.singleton("ods.orders.amount"),
                singleAliasRes.getConditionColumnsByType(ConditionType.HAVING).stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));
        assertEquals(Collections.singleton("ods.orders.amount"),
                singleAliasRes.getConditionColumnsByType(ConditionType.ORDER_BY).stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        // 13. 相关子查询无表前缀引用外层 CTE / 带元数据物理表列
        SqlLineageResult corrRes = getParser().parseLineage(
                "WITH outer_cte AS (SELECT uid, region FROM dim.users) " +
                        "SELECT uid, (SELECT MAX(o.amt) FROM ods.orders o WHERE o.user_id = uid) AS max_amt FROM outer_cte");
        assertEquals(new HashSet<>(Arrays.asList("ods.orders.user_id", "dim.users.uid")),
                corrRes.getConditionColumnsByType(ConditionType.WHERE).stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        // 14. 省略列名的 INSERT ... ON CONFLICT DO UPDATE 通过 MetadataProvider 匹配列与 EXCLUDED
        SqlLineageResult metaUpsert = getParser().parseLineage(
                "INSERT INTO dwd.users SELECT u_id, u_name, u_lv, u_sc FROM ods.u " +
                        "ON CONFLICT (id) DO UPDATE SET score = dwd.users.score + EXCLUDED.score", metaEnv);
        ColumnLineage scoreCol = metaUpsert.getColumnLineages().get(3);
        assertEquals("dwd.users.score", scoreCol.getTargetColumn().getFullColumnName());
        assertEquals(new HashSet<>(Arrays.asList("ods.u.u_sc", "dwd.users.score")),
                scoreCol.getSourceColumns().stream().map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));
        // 来源列的 TableInfo.operatorType 统一为 SELECT
        assertTrue(scoreCol.getSourceColumns().stream().allMatch(c -> c.getTableInfo().getOperatorType() == OperatorType.SELECT));

        // 15. 带标签美元符字符串 $tag$...$tag$、COUNT(ALL ...) 与 DISTINCT ON (...)
        List<SqlLineageResult> taggedDollar = getParser().parseLineages(
                "SELECT DISTINCT ON (dept_id) $body$x;y$body$ AS tag_s, COUNT(ALL emp_id) OVER (PARTITION BY dept_id) AS cnt FROM ods.emp; " +
                        "SELECT 1 AS k;");
        assertEquals(2, taggedDollar.size());
        assertEquals(Collections.singleton("ods.emp.dept_id"),
                taggedDollar.get(0).getConditionColumnsByType(ConditionType.GROUP_BY).stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        // 16. GROUP BY 1 / ORDER BY 2 位置序号引用正确映射到对应 SELECT 列
        SqlLineageResult ordinalRes = getParser().parseLineage(
                "SELECT region, SUM(amount) AS total_amt FROM ods.orders GROUP BY 1 ORDER BY 2 DESC");
        assertEquals(Collections.singleton("ods.orders.region"),
                ordinalRes.getConditionColumnsByType(ConditionType.GROUP_BY).stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));
        assertEquals(Collections.singleton("ods.orders.amount"),
                ordinalRes.getConditionColumnsByType(ConditionType.ORDER_BY).stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        // 17. SELECT CASE WHEN EXISTS (SELECT 1 FROM ...) 中的过滤关联字段传播到目标列血缘
        SqlLineageResult existsRes = getParser().parseLineage(
                "SELECT u.id, CASE WHEN EXISTS (SELECT 1 FROM ods.vip v WHERE v.uid = u.id) THEN 1 ELSE 0 END AS is_vip " +
                        "FROM dim.users u");
        assertEquals(new HashSet<>(Arrays.asList("ods.vip.uid", "dim.users.id")),
                existsRes.getColumnLineages().get(1).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        // 18. 跨库同名会话视图按当前默认 Schema 隔离，不互相覆盖也不误拦截其他库物理表
        List<SqlLineageResult> scopedViews = getParser().parseLineages(
                "CREATE VIEW db1.v_rpt AS SELECT a_col FROM ods.t1;\n" +
                        "CREATE VIEW db2.v_rpt AS SELECT b_col FROM ods.t2;\n" +
                        "USE db1;\n" +
                        "INSERT INTO rpt_out1 SELECT a_col FROM v_rpt;\n" +
                        "USE db3;\n" +
                        "INSERT INTO rpt_out2 SELECT c_col FROM v_rpt;");
        assertEquals(Collections.singleton("ods.t1.a_col"),
                scopedViews.get(3).getColumnLineages().get(0).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));
        assertEquals(Collections.singleton("db3.v_rpt.c_col"),
                scopedViews.get(5).getColumnLineages().get(0).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        // 19. SubquerySource 列别名重命名后不匹配旧列名 + PhysicalTableSource 列别名 AS u(uid, uname) 映射元数据
        SqlLineageResult aliasRenameRes = getParser().parseLineage(
                "SELECT uid, uname FROM ods.users AS u(uid, uname, ulevel, uscore)", metaEnv);
        assertEquals(Collections.singleton("ods.users.id"),
                aliasRenameRes.getColumnLineages().get(0).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));
        assertEquals(Collections.singleton("ods.users.name"),
                aliasRenameRes.getColumnLineages().get(1).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));
    }
}
