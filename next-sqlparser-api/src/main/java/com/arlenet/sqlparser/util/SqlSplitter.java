package com.arlenet.sqlparser.util;

import java.util.ArrayList;
import java.util.List;

/**
 * SQL 脚本切分工具：按分号 ';' 安全切分多条 SQL 语句，忽略字符串字面量、反引号标识符和注释中的分号
 */
public final class SqlSplitter {

    private SqlSplitter() {
    }

    public static List<String> split(String sqlScript) {
        List<String> statements = new ArrayList<>();
        if (sqlScript == null || sqlScript.trim().isEmpty()) {
            return statements;
        }

        StringBuilder current = new StringBuilder();
        int len = sqlScript.length();
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        boolean inBacktick = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;

        for (int i = 0; i < len; i++) {
            char c = sqlScript.charAt(i);
            char next = (i + 1 < len) ? sqlScript.charAt(i + 1) : '\0';

            if (inLineComment) {
                current.append(c);
                if (c == '\n') {
                    inLineComment = false;
                }
                continue;
            }

            if (inBlockComment) {
                current.append(c);
                if (c == '*' && next == '/') {
                    current.append(next);
                    i++;
                    inBlockComment = false;
                }
                continue;
            }

            if (inSingleQuote) {
                current.append(c);
                if (c == '\\' && next != '\0') {
                    current.append(next);
                    i++;
                } else if (c == '\'' && next == '\'') {
                    current.append(next);
                    i++;
                } else if (c == '\'') {
                    inSingleQuote = false;
                }
                continue;
            }

            if (inDoubleQuote) {
                current.append(c);
                if (c == '\\' && next != '\0') {
                    current.append(next);
                    i++;
                } else if (c == '"' && next == '"') {
                    current.append(next);
                    i++;
                } else if (c == '"') {
                    inDoubleQuote = false;
                }
                continue;
            }

            if (inBacktick) {
                current.append(c);
                if (c == '`' && next == '`') {
                    current.append(next);
                    i++;
                } else if (c == '`') {
                    inBacktick = false;
                }
                continue;
            }

            // 检测注释开始
            if (c == '-' && next == '-') {
                inLineComment = true;
                current.append(c).append(next);
                i++;
                continue;
            }
            if (c == '/' && next == '*') {
                inBlockComment = true;
                current.append(c).append(next);
                i++;
                continue;
            }

            // 检测引号/反引号开始
            if (c == '\'') {
                inSingleQuote = true;
                current.append(c);
                continue;
            }
            if (c == '"') {
                inDoubleQuote = true;
                current.append(c);
                continue;
            }
            if (c == '`') {
                inBacktick = true;
                current.append(c);
                continue;
            }

            // 语句分隔符
            if (c == ';') {
                String stmt = current.toString().trim();
                if (!stmt.isEmpty() && !isOnlyComments(stmt)) {
                    statements.add(stmt);
                }
                current.setLength(0);
                continue;
            }

            current.append(c);
        }

        String tail = current.toString().trim();
        if (!tail.isEmpty() && !isOnlyComments(tail)) {
            statements.add(tail);
        }
        return statements;
    }

    private static boolean isOnlyComments(String stmt) {
        String stripped = stmt.replaceAll("(?s)/\\*.*?\\*/", "")
                .replaceAll("(?m)--.*?$", "")
                .trim();
        return stripped.isEmpty();
    }
}
