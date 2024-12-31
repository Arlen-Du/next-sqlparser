package com.arlenet.sqlparser.spark;

import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.data.TableInfo;

import java.util.Collections;
import java.util.List;

public class SparkSqlParser implements NextSqlParser {

    @Override
    public List<TableInfo> parseTableList(String sql) {
        System.out.println("I am a spark sql parser");
        return Collections.emptyList();
    }
}
