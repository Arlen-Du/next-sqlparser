package com.arlenet.sqlparser.test;

import com.arlenet.sqlparser.api.MetadataProvider;
import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.api.NextSqlParserFactory;
import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.data.ColumnInfo;
import com.arlenet.sqlparser.data.ColumnLineage;
import com.arlenet.sqlparser.data.SqlLineageResult;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.enums.ConditionType;
import com.arlenet.sqlparser.enums.DatabaseType;
import com.arlenet.sqlparser.enums.OperatorType;
import com.arlenet.sqlparser.exception.SqlParseException;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Spark SQL 表血缘、字段血缘及关联/过滤条件字段单元测试
 */
public class SparkSqlLineageTest {

    private NextSqlParser getParser() {
        return NextSqlParserFactory.getInstance(DatabaseType.Spark);
    }

    @Test
    public void testSimpleJoinAndWhereConditions() {
        String sql = "SELECT u.id AS user_id, u.name, o.amount + 10 AS final_amt " +
                "FROM ods.users u " +
                "JOIN ods.orders o ON u.id = o.user_id " +
                "WHERE o.status = 'PAID' AND u.age > 18";

        SqlLineageResult result = getParser().parseLineage(sql);

        // 1. 校验物理表列表
        assertEquals(2, result.getTables().size());
        Set<String> tableNames = result.getTables().stream()
                .map(TableInfo::getFullTableName)
                .collect(Collectors.toSet());
        assertTrue(tableNames.contains("ods.users"));
        assertTrue(tableNames.contains("ods.orders"));

        // 2. 校验字段直接血缘
        assertEquals(3, result.getColumnLineages().size());
        ColumnLineage col0 = result.getColumnLineages().get(0);
        assertEquals("user_id", col0.getTargetColumn().getColumnName());
        assertEquals(Collections.singleton("ods.users.id"),
                col0.getSourceColumns().stream().map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        ColumnLineage col2 = result.getColumnLineages().get(2);
        assertEquals("final_amt", col2.getTargetColumn().getColumnName());
        assertEquals(Collections.singleton("ods.orders.amount"),
                col2.getSourceColumns().stream().map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        // 3. 校验 JOIN_ON 和 WHERE 关联/过滤字段
        Set<String> joinCols = result.getConditionColumnsByType(ConditionType.JOIN_ON).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(Arrays.asList("ods.users.id", "ods.orders.user_id").stream().collect(Collectors.toSet()), joinCols);

        Set<String> whereCols = result.getConditionColumnsByType(ConditionType.WHERE).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(Arrays.asList("ods.orders.status", "ods.users.age").stream().collect(Collectors.toSet()), whereCols);
    }

    @Test
    public void testCteSubqueryAndInsertOverwrite() {
        String sql = "WITH cte_order AS (\n" +
                "    SELECT user_id, SUM(amount) AS total_amt\n" +
                "    FROM ods.orders\n" +
                "    WHERE dt = '2026-11-18'\n" +
                "    GROUP BY user_id\n" +
                ")\n" +
                "INSERT OVERWRITE TABLE dws.user_report\n" +
                "SELECT\n" +
                "    u.id AS uid,\n" +
                "    COALESCE(c.total_amt, 0) + u.base_score AS final_score\n" +
                "FROM dim.users u\n" +
                "LEFT JOIN cte_order c ON u.id = c.user_id";

        SqlLineageResult result = getParser().parseLineage(sql);

        // 1. 操作类型与目标表校验（CTE 不应出现在物理表列表中）
        assertEquals(OperatorType.INSERT, result.getOperatorType());
        assertNotNull(result.getTableLineage().getTargetTable());
        assertEquals("dws.user_report", result.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(2, result.getTableLineage().getSourceTables().size());

        // 2. 穿透 CTE 的字段血缘校验
        assertEquals(2, result.getColumnLineages().size());
        ColumnLineage scoreLineage = result.getColumnLineages().get(1);
        assertEquals("dws.user_report.final_score", scoreLineage.getTargetColumn().getFullColumnName());
        Set<String> scoreSources = scoreLineage.getSourceColumns().stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertTrue(scoreSources.contains("ods.orders.amount"));
        assertTrue(scoreSources.contains("dim.users.base_score"));

        // 3. 穿透 CTE 的关联/过滤字段校验
        Set<String> allCondCols = result.getAllConditionColumnSet().stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertTrue(allCondCols.contains("ods.orders.dt"));
        assertTrue(allCondCols.contains("ods.orders.user_id"));
        assertTrue(allCondCols.contains("dim.users.id"));
    }

    @Test
    public void testUnionAllAndLateralViewExplode() {
        String sql = "CREATE TABLE dwd.user_tags AS\n" +
                "SELECT user_id, tag\n" +
                "FROM (\n" +
                "    SELECT id AS user_id, tag_array FROM ods.user_profile_a\n" +
                "    UNION ALL\n" +
                "    SELECT uid AS user_id, tags AS tag_array FROM ods.user_profile_b\n" +
                ") t\n" +
                "LATERAL VIEW EXPLODE(t.tag_array) tmp_tbl AS tag";

        SqlLineageResult result = getParser().parseLineage(sql);

        assertEquals(OperatorType.CREATE_TABLE_AS_SELECT, result.getOperatorType());
        assertEquals("dwd.user_tags", result.getTableLineage().getTargetTable().getFullTableName());

        assertEquals(2, result.getColumnLineages().size());
        Set<String> userIdSources = result.getColumnLineages().get(0).getSourceColumns().stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(Arrays.asList("ods.user_profile_a.id", "ods.user_profile_b.uid").stream().collect(Collectors.toSet()),
                userIdSources);

        Set<String> tagSources = result.getColumnLineages().get(1).getSourceColumns().stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(Arrays.asList("ods.user_profile_a.tag_array", "ods.user_profile_b.tags").stream().collect(Collectors.toSet()),
                tagSources);
    }

    @Test
    public void testSelectStarWithMetadataProvider() {
        MetadataProvider metadataProvider = (catalog, database, table) -> {
            if ("users".equalsIgnoreCase(table)) {
                return Arrays.asList("id", "username", "email");
            }
            if ("users_backup".equalsIgnoreCase(table)) {
                return Arrays.asList("user_id", "user_name", "user_email");
            }
            return Collections.emptyList();
        };

        Environment env = Environment.builder()
                .databaseType(DatabaseType.Spark)
                .defaultDatabase("default_db")
                .metadataProvider(metadataProvider)
                .build();

        String sql = "INSERT INTO users_backup SELECT * FROM users";
        SqlLineageResult result = getParser().parseLineage(sql, env);

        assertEquals(3, result.getColumnLineages().size());
        assertEquals("default_db.users_backup.user_id", result.getColumnLineages().get(0).getTargetColumn().getFullColumnName());
        assertEquals(Collections.singleton("default_db.users.id"),
                result.getColumnLineages().get(0).getSourceColumns().stream().map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));
    }

    @Test
    public void testMergeIntoAndSubqueryInWhere() {
        String sql = "MERGE INTO dwd.target_orders t\n" +
                "USING (SELECT order_id, new_amt, dt FROM ods.delta_orders WHERE dt = '2026-11-18') s\n" +
                "ON t.id = s.order_id\n" +
                "WHEN MATCHED AND s.new_amt > 0 THEN UPDATE SET t.amount = s.new_amt + t.fee\n" +
                "WHEN NOT MATCHED THEN INSERT (id, amount) VALUES (s.order_id, s.new_amt)";

        SqlLineageResult result = getParser().parseLineage(sql);

        assertEquals(OperatorType.MERGE, result.getOperatorType());
        assertEquals("dwd.target_orders", result.getTableLineage().getTargetTable().getFullTableName());

        ColumnLineage amountLineage = result.getColumnLineages().stream()
                .filter(c -> "amount".equals(c.getTargetColumn().getColumnName()))
                .findFirst()
                .orElse(null);
        assertNotNull(amountLineage);
        Set<String> amtSources = amountLineage.getSourceColumns().stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertTrue(amtSources.contains("ods.delta_orders.new_amt"));
        assertTrue(amtSources.contains("dwd.target_orders.fee"));

        Set<String> joinCols = result.getConditionColumnsByType(ConditionType.JOIN_ON).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertTrue(joinCols.contains("dwd.target_orders.id"));
        assertTrue(joinCols.contains("ods.delta_orders.order_id"));
    }

    @Test
    public void testMultiStatementScriptAndMultiInsert() {
        String script = "-- Step 1: switch database\n" +
                "USE dws;\n" +
                "-- Step 2: create temp view with ';' inside string literal\n" +
                "CREATE TEMPORARY VIEW tmp_orders AS\n" +
                "SELECT id, user_id, amount FROM ods.orders WHERE note != 'a;b';\n" +
                "-- Step 3: multi-insert into two target tables\n" +
                "FROM tmp_orders\n" +
                "INSERT OVERWRITE TABLE order_summary_a SELECT user_id, SUM(amount) AS amt GROUP BY user_id\n" +
                "INSERT INTO TABLE order_summary_b SELECT id, amount;";

        List<SqlLineageResult> results = getParser().parseLineages(script);
        assertEquals(4, results.size());

        SqlLineageResult branchA = results.get(2);
        assertEquals("dws.order_summary_a", branchA.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(Collections.singleton("ods.orders.amount"),
                branchA.getColumnLineages().get(1).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName)
                        .collect(Collectors.toSet()));

        SqlLineageResult branchB = results.get(3);
        assertEquals("dws.order_summary_b", branchB.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(Collections.singleton("ods.orders.id"),
                branchB.getColumnLineages().get(0).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName)
                        .collect(Collectors.toSet()));
    }

    @Test
    public void testSparkSyntaxErrorThrowsSqlParseException() {
        assertThrows(SqlParseException.class, () -> getParser().parseLineage("SELECT * FORM users"));
    }
}
