package com.arlenet.sqlparser.enums;

public enum DatabaseType {
    SPARK("com.arlenet.sqlparser.spark.SparkSqlParser");

    final String parserClass;

    DatabaseType(String parserClass) {
        this.parserClass = parserClass;
    }

    public String getParserClass() {
        return parserClass;
    }
}
