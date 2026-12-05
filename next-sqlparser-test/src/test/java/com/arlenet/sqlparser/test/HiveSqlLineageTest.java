package com.arlenet.sqlparser.test;

import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.api.NextSqlParserFactory;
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
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hive SQL 表血缘、字段血缘、LATERAL VIEW、多路插入及多语句脚本单元测试
 */
public class HiveSqlLineageTest {

    private NextSqlParser getParser() {
        return NextSqlParserFactory.getInstance(DatabaseType.Hive);
    }

    @Test
    public void testHiveCteInsertOverwritePartitionAndConditions() {
        String sql = "WITH cte_pay AS (\n" +
                "    SELECT user_id, SUM(amount) AS total_pay\n" +
                "    FROM ods.hive_orders\n" +
                "    WHERE dt = '2026-11-21'\n" +
                "    GROUP BY user_id\n" +
                ")\n" +
                "INSERT OVERWRITE TABLE dws.user_pay_report PARTITION (dt = '2026-11-21')\n" +
                "SELECT u.id AS uid, COALESCE(p.total_pay, 0) + u.init_amt AS final_amt\n" +
                "FROM dim.hive_users u\n" +
                "LEFT OUTER JOIN cte_pay p ON u.id = p.user_id\n" +
                "WHERE u.status = 1";

        SqlLineageResult result = getParser().parseLineage(sql);

        assertEquals(OperatorType.INSERT, result.getOperatorType());
        assertEquals("dws.user_pay_report", result.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(2, result.getTableLineage().getSourceTables().size());

        assertEquals(2, result.getColumnLineages().size());
        ColumnLineage col1 = result.getColumnLineages().get(1);
        assertEquals("dws.user_pay_report.final_amt", col1.getTargetColumn().getFullColumnName());
        Set<String> srcCols = col1.getSourceColumns().stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertTrue(srcCols.contains("ods.hive_orders.amount"));
        assertTrue(srcCols.contains("dim.hive_users.init_amt"));

        Set<String> joinCols = result.getConditionColumnsByType(ConditionType.JOIN_ON).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(Arrays.asList("dim.hive_users.id", "ods.hive_orders.user_id").stream().collect(Collectors.toSet()),
                joinCols);

        Set<String> whereCols = result.getConditionColumnsByType(ConditionType.WHERE).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertTrue(whereCols.contains("ods.hive_orders.dt"));
        assertTrue(whereCols.contains("dim.hive_users.status"));
    }

    @Test
    public void testHiveLateralViewExplodeAndUnionAll() {
        String sql = "CREATE TABLE dwd.hive_user_tags AS\n" +
                "SELECT t.uid, lv.tag\n" +
                "FROM (\n" +
                "    SELECT id AS uid, tags FROM ods.user_tag_a\n" +
                "    UNION ALL\n" +
                "    SELECT user_id AS uid, tag_list AS tags FROM ods.user_tag_b\n" +
                ") t\n" +
                "LATERAL VIEW EXPLODE(t.tags) lv AS tag";

        SqlLineageResult result = getParser().parseLineage(sql);

        assertEquals(OperatorType.CREATE_TABLE_AS_SELECT, result.getOperatorType());
        assertEquals("dwd.hive_user_tags", result.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(2, result.getColumnLineages().size());

        Set<String> tagSources = result.getColumnLineages().get(1).getSourceColumns().stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(Arrays.asList("ods.user_tag_a.tags", "ods.user_tag_b.tag_list").stream().collect(Collectors.toSet()),
                tagSources);
    }

    @Test
    public void testHiveMultiStatementAndMultiInsert() {
        String script = "USE dws;\n" +
                "CREATE VIEW v_ods_orders AS SELECT id, user_id, amount FROM ods.raw_orders WHERE amount > 0;\n" +
                "FROM v_ods_orders\n" +
                "INSERT OVERWRITE TABLE order_sum_by_user SELECT user_id, SUM(amount) AS total_amt GROUP BY user_id\n" +
                "INSERT INTO TABLE order_detail_copy SELECT id, amount;";

        List<SqlLineageResult> results = getParser().parseLineages(script);
        assertEquals(4, results.size());

        SqlLineageResult branch1 = results.get(2);
        assertEquals("dws.order_sum_by_user", branch1.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(Collections.singleton("ods.raw_orders.amount"),
                branch1.getColumnLineages().get(1).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName)
                        .collect(Collectors.toSet()));

        SqlLineageResult branch2 = results.get(3);
        assertEquals("dws.order_detail_copy", branch2.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(Collections.singleton("ods.raw_orders.id"),
                branch2.getColumnLineages().get(0).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName)
                        .collect(Collectors.toSet()));
    }

    @Test
    public void testHiveSyntaxErrorThrowsSqlParseException() {
        assertThrows(SqlParseException.class, () -> getParser().parseLineage("SELECT * FORM ods.hive_orders"));
    }

    @Test
    public void testHiveJoinUsingScopedAndExistsInSelect() {
        // 链式 JOIN USING 后再 JOIN 第三张表，USING 列不混入第三张表
        SqlLineageResult usingRes = getParser().parseLineage(
                "SELECT id, a.x, b.y FROM ods.a a JOIN ods.b b USING (id) JOIN ods.c c ON c.k = b.k");
        assertEquals(new java.util.HashSet<>(Arrays.asList("ods.a.id", "ods.b.id")),
                usingRes.getColumnLineages().get(0).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName)
                        .collect(Collectors.toSet()));

        // SELECT 中 EXISTS (SELECT 1 FROM ...) 收集内部过滤/关联列
        SqlLineageResult existsRes = getParser().parseLineage(
                "SELECT u.id, IF(EXISTS (SELECT 1 FROM ods.vip v WHERE v.uid = u.id), 1, 0) AS is_vip FROM dim.users u");
        assertEquals(new java.util.HashSet<>(Arrays.asList("ods.vip.uid", "dim.users.id")),
                existsRes.getColumnLineages().get(1).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName)
                        .collect(Collectors.toSet()));
    }
}
