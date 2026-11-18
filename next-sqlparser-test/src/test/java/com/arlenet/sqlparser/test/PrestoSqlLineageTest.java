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
 * Presto SQL 表血缘、字段血缘及关联/过滤条件字段单元测试
 */
public class PrestoSqlLineageTest {

    private NextSqlParser getParser() {
        return NextSqlParserFactory.getInstance(DatabaseType.Presto);
    }

    @Test
    public void testPrestoCteJoinAndConditions() {
        String sql = "INSERT INTO hive.dws.region_report (region_name, sales_amt)\n" +
                "WITH regional_sales AS (\n" +
                "    SELECT region, SUM(amount) AS total_sales\n" +
                "    FROM hive.ods.orders\n" +
                "    WHERE order_date >= DATE '2026-01-01'\n" +
                "    GROUP BY region\n" +
                ")\n" +
                "SELECT r.name, rs.total_sales\n" +
                "FROM hive.dim.regions r\n" +
                "JOIN regional_sales rs ON r.code = rs.region\n" +
                "WHERE rs.total_sales > 1000\n" +
                "ORDER BY rs.total_sales DESC";

        SqlLineageResult result = getParser().parseLineage(sql);

        // 1. 表级血缘校验
        assertEquals(OperatorType.INSERT, result.getOperatorType());
        assertEquals("hive.dws.region_report", result.getTableLineage().getTargetTable().getFullTableName());
        Set<String> sourceTableNames = result.getTableLineage().getSourceTables().stream()
                .map(t -> t.getFullTableName())
                .collect(Collectors.toSet());
        assertEquals(Arrays.asList("hive.ods.orders", "hive.dim.regions").stream().collect(Collectors.toSet()),
                sourceTableNames);

        // 2. 字段直接血缘校验（绑定到 INSERT 指定的列名 region_name, sales_amt）
        assertEquals(2, result.getColumnLineages().size());
        ColumnLineage col0 = result.getColumnLineages().get(0);
        assertEquals("hive.dws.region_report.region_name", col0.getTargetColumn().getFullColumnName());
        assertEquals(Collections.singleton("hive.dim.regions.name"),
                col0.getSourceColumns().stream().map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        ColumnLineage col1 = result.getColumnLineages().get(1);
        assertEquals("hive.dws.region_report.sales_amt", col1.getTargetColumn().getFullColumnName());
        assertEquals(Collections.singleton("hive.ods.orders.amount"),
                col1.getSourceColumns().stream().map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        // 3. 关联/过滤/分组/排序字段校验
        Set<String> joinCols = result.getConditionColumnsByType(ConditionType.JOIN_ON).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(Arrays.asList("hive.dim.regions.code", "hive.ods.orders.region").stream().collect(Collectors.toSet()),
                joinCols);

        Set<String> whereCols = result.getConditionColumnsByType(ConditionType.WHERE).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertTrue(whereCols.contains("hive.ods.orders.order_date"));
        assertTrue(whereCols.contains("hive.ods.orders.amount"));

        Set<String> groupCols = result.getConditionColumnsByType(ConditionType.GROUP_BY).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(Collections.singleton("hive.ods.orders.region"), groupCols);

        Set<String> orderCols = result.getConditionColumnsByType(ConditionType.ORDER_BY).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(Collections.singleton("hive.ods.orders.amount"), orderCols);
    }

    @Test
    public void testPrestoUnnestAndUnion() {
        String sql = "CREATE TABLE hive.dwd.unnest_items AS\n" +
                "SELECT u.user_id, t.item_id\n" +
                "FROM hive.ods.user_cart u\n" +
                "CROSS JOIN UNNEST(u.items) AS t (item_id)";

        SqlLineageResult result = getParser().parseLineage(sql);

        assertEquals(OperatorType.CREATE_TABLE_AS_SELECT, result.getOperatorType());
        assertEquals(2, result.getColumnLineages().size());
        assertEquals(Collections.singleton("hive.ods.user_cart.items"),
                result.getColumnLineages().get(1).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName)
                        .collect(Collectors.toSet()));
    }

    @Test
    public void testPrestoWindowAndCaseWhenLineage() {
        String sql = "CREATE OR REPLACE VIEW hive.ads.v_user_rank AS\n" +
                "SELECT\n" +
                "    u.user_id,\n" +
                "    CASE WHEN o.total_amt > 1000 THEN 'VIP' ELSE u.default_level END AS user_level,\n" +
                "    ROW_NUMBER() OVER (PARTITION BY u.dept_id ORDER BY o.total_amt DESC) AS rn\n" +
                "FROM hive.dim.users u\n" +
                "INNER JOIN (\n" +
                "    SELECT user_id, SUM(pay_amt) AS total_amt\n" +
                "    FROM hive.dwd.fact_orders\n" +
                "    GROUP BY user_id\n" +
                "    HAVING SUM(pay_amt) > 0\n" +
                ") o ON u.user_id = o.user_id";

        SqlLineageResult result = getParser().parseLineage(sql);

        assertEquals(OperatorType.CREATE_VIEW, result.getOperatorType());
        assertEquals("hive.ads.v_user_rank", result.getTableLineage().getTargetTable().getFullTableName());

        Set<String> levelSources = result.getColumnLineages().get(1).getSourceColumns().stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(Arrays.asList("hive.dwd.fact_orders.pay_amt", "hive.dim.users.default_level").stream().collect(Collectors.toSet()),
                levelSources);

        Set<String> rnSources = result.getColumnLineages().get(2).getSourceColumns().stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(Arrays.asList("hive.dim.users.dept_id", "hive.dwd.fact_orders.pay_amt").stream().collect(Collectors.toSet()),
                rnSources);

        Set<String> havingCols = result.getConditionColumnsByType(ConditionType.HAVING).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(Collections.singleton("hive.dwd.fact_orders.pay_amt"), havingCols);
    }

    @Test
    public void testPrestoMultiStatementAndSyntaxError() {
        String script = "USE hive.dws;\n" +
                "CREATE VIEW v_active_users AS SELECT id, name FROM hive.ods.users WHERE status = 'ACTIVE';\n" +
                "INSERT INTO active_user_names SELECT id, name FROM v_active_users;";

        List<SqlLineageResult> results = getParser().parseLineages(script);
        assertEquals(3, results.size());
        SqlLineageResult insertRes = results.get(2);
        assertEquals("hive.dws.active_user_names", insertRes.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(Collections.singleton("hive.ods.users.name"),
                insertRes.getColumnLineages().get(1).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName)
                        .collect(Collectors.toSet()));

        assertThrows(SqlParseException.class, () -> getParser().parseLineage("SELECT * FORM hive.ods.users"));
    }
}
