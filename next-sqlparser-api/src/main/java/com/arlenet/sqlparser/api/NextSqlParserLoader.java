package com.arlenet.sqlparser.api;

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

    public static NextSqlParser getParserInstance(String className) {
        if(sqlParserLoader == null) {
            synchronized (NextSqlParserLoader.class) {
                if(sqlParserLoader == null) {
                    sqlParserLoader = new NextSqlParserLoader();
                }
            }
        }
        NextSqlParser parser = sqlParserLoader.sqlParserMap.get(className);
        if(parser == null) {
            throw new RuntimeException("No parser found for class: " + className);
        }
        return parser;
    }
}
