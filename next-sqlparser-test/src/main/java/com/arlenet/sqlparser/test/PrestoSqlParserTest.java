package com.arlenet.sqlparser.test;

import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.api.NextSqlParserFactory;
import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.enums.DatabaseType;

import java.util.List;

public class PrestoSqlParserTest {
    public static void main(String[] args) {
        Environment env = new Environment();
        env.setDatabaseType(DatabaseType.Presto);
        NextSqlParser parser = NextSqlParserFactory.getInstance(env);

        String sql = "select * from a,b,c";
        List<TableInfo> tableInfos = parser.parseTableList(sql);
        System.out.printf("tableInfos:%s\n", tableInfos);
    }
}
