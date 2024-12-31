package com.arlenet.sqlparser.api;

import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.enums.DatabaseType;

public class NextSqlParserFactory {

    public static NextSqlParser getInstance(Environment environment) {
        DatabaseType databaseType = environment.getDatabaseType();
        return NextSqlParserLoader.getParserInstance(databaseType.getParserClass());
    }
}
