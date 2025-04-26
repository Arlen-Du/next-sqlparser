package com.arlenet.sqlparser.api;

import com.arlenet.sqlparser.constants.Environment;

public class NextSqlParserFactory {

    public static NextSqlParser getInstance(Environment environment) {
        return NextSqlParserLoader.getParserInstance(environment);

    }
}
