package com.arlenet.sqlparser.api;

import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.enums.DatabaseType;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.ServiceLoader;

public class NextSqlParserLoader {
    private static volatile NextSqlParserLoader sqlParserLoader;

    private final Map<DatabaseType, NextSqlParser> typeParserMap;
    private final Map<String, NextSqlParser> classParserMap;

    private NextSqlParserLoader() {
        ServiceLoader<NextSqlParser> loader = ServiceLoader.load(NextSqlParser.class);
        typeParserMap = new EnumMap<>(DatabaseType.class);
        classParserMap = new HashMap<>();
        for (NextSqlParser parser : loader) {
            if (parser.getDatabaseType() != null) {
                typeParserMap.put(parser.getDatabaseType(), parser);
            }
            classParserMap.put(parser.getClass().getName(), parser);
        }
    }

    public static NextSqlParser getParserInstance(Environment environment) {
        if (environment == null || environment.getDatabaseType() == null) {
            throw new IllegalArgumentException("Environment and DatabaseType must not be null");
        }
        if (sqlParserLoader == null) {
            synchronized (NextSqlParserLoader.class) {
                if (sqlParserLoader == null) {
                    sqlParserLoader = new NextSqlParserLoader();
                }
            }
        }
        DatabaseType databaseType = environment.getDatabaseType();
        NextSqlParser parser = sqlParserLoader.typeParserMap.get(databaseType);
        if (parser == null && databaseType.getParserClass() != null) {
            parser = sqlParserLoader.classParserMap.get(databaseType.getParserClass());
        }
        if (parser == null) {
            throw new RuntimeException("No parser found for database type: " + databaseType);
        }
        return parser;
    }
}
