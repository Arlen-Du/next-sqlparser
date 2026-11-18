package com.arlenet.sqlparser.test;

import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.api.NextSqlParserFactory;
import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.data.SqlLineageResult;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.enums.DatabaseType;

import java.util.List;

public class PrestoSqlParserTest {
    public static void main(String[] args) {
        Environment env = new Environment();
        env.setDatabaseType(DatabaseType.Presto);
        NextSqlParser parser = NextSqlParserFactory.getInstance(env);

        String sql = "SELECT a.id, b.name, c.amt FROM a JOIN b ON a.id = b.id JOIN c ON b.cid = c.id WHERE c.amt > 100";
        List<TableInfo> tableInfos = parser.parseTableList(sql);
        System.out.printf("tableInfos: %s%n", tableInfos);

        SqlLineageResult lineage = parser.parseLineage(sql, env);
        System.out.printf("columnLineages: %s%n", lineage.getColumnLineages());
        System.out.printf("conditionColumns: %s%n", lineage.getConditionColumns());
    }
}
