package com.arlenet.sqlparser.enums;

import lombok.Getter;

@Getter
public enum DatabaseType {
    SPARK("com.arlenet.sqlparser.spark.SparkSqlParser"),
    PRESTO("com.arlenet.sqlparser.presto.PrestoSqlParser"),
    STARROCKS("com.arlenet.sqlparser.starrocks.StarRocksSqlParser");

    final String parserClass;

    DatabaseType(String parserClass) {
        this.parserClass = parserClass;
    }
}
