package com.arlenet.sqlparser.api;

import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.enums.DatabaseType;

public class NextSqlParserFactory {

    public static NextSqlParser getInstance(Environment environment) {
        return NextSqlParserLoader.getParserInstance(environment);
    }

    public static NextSqlParser getInstance(DatabaseType databaseType) {
        Environment env = new Environment();
        env.setDatabaseType(databaseType);
        return NextSqlParserLoader.getParserInstance(env);
    }
}
