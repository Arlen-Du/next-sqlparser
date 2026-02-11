package com.arlenet.sqlparser.presto;

import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.enums.OperatorType;

import java.util.Arrays;
import java.util.List;

public class PrestoSqlParser implements NextSqlParser {

    @Override
    public List<TableInfo> parseTableList(String sql) {
        System.out.println("Presto SQL Parser:");
        return Arrays.asList(new TableInfo(null, null, "a", "a", OperatorType.SELECT)
                , new TableInfo(null, null, "b", "b", OperatorType.SELECT)
                , new TableInfo(null, null, "c", "c", OperatorType.SELECT));
    }
}
