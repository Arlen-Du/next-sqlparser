package com.arlenet.sqlparser.exception;

import lombok.Getter;

/**
 * 统一的 SQL 解析异常
 */
@Getter
public class SqlParseException extends RuntimeException {
    private final int line;
    private final int charPositionInLine;
    private final String sql;

    public SqlParseException(String message) {
        this(message, -1, -1, null, null);
    }

    public SqlParseException(String message, Throwable cause) {
        this(message, -1, -1, null, cause);
    }

    public SqlParseException(String message, int line, int charPositionInLine, String sql, Throwable cause) {
        super(formatMessage(message, line, charPositionInLine), cause);
        this.line = line;
        this.charPositionInLine = charPositionInLine;
        this.sql = sql;
    }

    private static String formatMessage(String message, int line, int charPositionInLine) {
        if (line > 0) {
            return String.format("SQL syntax error at line %d:%d - %s", line, charPositionInLine, message);
        }
        return message;
    }
}
