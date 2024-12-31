package com.arlenet.sqlparser.spark;

import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.enums.OperatorType;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class SparkSqlParser implements NextSqlParser {

    @Override
    public List<TableInfo> parseTableList(String sql) {
        System.out.println("Spark SQL Parser:");
        return Arrays.asList(new TableInfo(null, null, "a", OperatorType.SELECT)
                , new TableInfo(null, null, "b", OperatorType.SELECT)
                , new TableInfo(null, null, "c", OperatorType.SELECT));
    }
}
