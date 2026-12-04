package com.arlenet.sqlparser.enums;

import lombok.Getter;

@Getter
public enum DatabaseType {
    Spark("com.arlenet.sqlparser.spark.SparkSqlParser"),
    Presto("com.arlenet.sqlparser.presto.PrestoSqlParser"),
    StarRocks("com.arlenet.sqlparser.starrocks.StarRocksSqlParser"),
    Hive("com.arlenet.sqlparser.hive.HiveSqlParser"),
    HuaweiDWS("com.arlenet.sqlparser.huaweidws.HuaweiDwsSqlParser");

    final String parserClass;

    DatabaseType(String parserClass) {
        this.parserClass = parserClass;
    }
}
