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
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * StarRocks SQL 表血缘、字段血缘、多语句脚本及异常单元测试
 */
public class StarRocksSqlLineageTest {

    private NextSqlParser getParser() {
        return NextSqlParserFactory.getInstance(DatabaseType.StarRocks);
    }

    @Test
    public void testStarRocksCteJoinAndInsert() {
        String sql = "INSERT INTO dws.user_order_stats (uid, total_pay)\n" +
                "WITH valid_orders AS (\n" +
                "    SELECT user_id, pay_amount\n" +
                "    FROM ods.sr_orders\n" +
                "    WHERE status = 1\n" +
                ")\n" +
                "SELECT u.id, SUM(o.pay_amount)\n" +
                "FROM dim.sr_users u\n" +
                "JOIN valid_orders o ON u.id = o.user_id\n" +
                "GROUP BY u.id";

        SqlLineageResult result = getParser().parseLineage(sql);

        assertEquals(OperatorType.INSERT, result.getOperatorType());
        assertEquals("dws.user_order_stats", result.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(2, result.getTableLineage().getSourceTables().size());

        assertEquals(2, result.getColumnLineages().size());
        ColumnLineage col1 = result.getColumnLineages().get(1);
        assertEquals("dws.user_order_stats.total_pay", col1.getTargetColumn().getFullColumnName());
        assertEquals(Collections.singleton("ods.sr_orders.pay_amount"),
                col1.getSourceColumns().stream().map(ColumnInfo::getFullColumnName).collect(Collectors.toSet()));

        Set<String> joinCols = result.getConditionColumnsByType(ConditionType.JOIN_ON).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(Arrays.asList("dim.sr_users.id", "ods.sr_orders.user_id").stream().collect(Collectors.toSet()),
                joinCols);

        Set<String> whereCols = result.getConditionColumnsByType(ConditionType.WHERE).stream()
                .map(ColumnInfo::getFullColumnName)
                .collect(Collectors.toSet());
        assertEquals(Collections.singleton("ods.sr_orders.status"), whereCols);
    }

    @Test
    public void testStarRocksMultiStatementScriptAndMaterializedView() {
        String script = "USE ads;\n" +
                "CREATE MATERIALIZED VIEW mv_user_summary AS\n" +
                "SELECT user_id, COUNT(*) AS order_cnt, SUM(amount) AS total_amt\n" +
                "FROM ods.orders\n" +
                "GROUP BY user_id;\n" +
                "INSERT INTO rpt_final\n" +
                "SELECT user_id, total_amt FROM mv_user_summary WHERE order_cnt > 5;";

        List<SqlLineageResult> results = getParser().parseLineages(script);
        assertEquals(3, results.size());

        SqlLineageResult insertRes = results.get(2);
        assertEquals("ads.rpt_final", insertRes.getTableLineage().getTargetTable().getFullTableName());
        assertEquals(2, insertRes.getColumnLineages().size());
        assertEquals(Collections.singleton("ods.orders.amount"),
                insertRes.getColumnLineages().get(1).getSourceColumns().stream()
                        .map(ColumnInfo::getFullColumnName)
                        .collect(Collectors.toSet()));
    }

    @Test
    public void testStarRocksSyntaxErrorThrowsSqlParseException() {
        String badSql = "SELECT * FORM ods.orders";
        assertThrows(SqlParseException.class, () -> getParser().parseLineage(badSql));
    }
}
