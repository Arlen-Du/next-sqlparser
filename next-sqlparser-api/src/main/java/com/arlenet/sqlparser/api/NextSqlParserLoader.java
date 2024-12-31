package com.arlenet.sqlparser.api;

import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.enums.DatabaseType;

import java.util.HashMap;
import java.util.Map;
import java.util.ServiceLoader;

public class NextSqlParserLoader {
    private static volatile NextSqlParserLoader sqlParserLoader;

    private final Map<String, NextSqlParser> sqlParserMap;

    private NextSqlParserLoader() {
        ServiceLoader<NextSqlParser> loader = ServiceLoader.load(NextSqlParser.class);
        sqlParserMap = new HashMap<>();
        for(NextSqlParser parser : loader) {
            sqlParserMap.put(parser.getClass().getName(), parser);
        }
    }

    public static NextSqlParser getParserInstance(Environment environment) {
        if(sqlParserLoader == null) {
            synchronized (NextSqlParserLoader.class) {
                if(sqlParserLoader == null) {
                    sqlParserLoader = new NextSqlParserLoader();
                }
            }
        }
        DatabaseType databaseType = environment.getDatabaseType();
        NextSqlParser parser = sqlParserLoader.sqlParserMap.get(databaseType.getParserClass());
        if(parser == null) {
            throw new RuntimeException("No parser found for database type: " + databaseType);
        }
        return parser;
    }
}
