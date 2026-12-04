package com.arlenet.sqlparser.util;

import java.util.ArrayList;
import java.util.List;

/**
 * SQL 脚本切分工具：按分号 ';' 安全切分多条 SQL 语句，
 * 忽略字符串字面量（含 PG/DWS 美元符 $$...$$ 与 E'...'）、双引号/反引号标识符及注释中的分号。
 */
public final class SqlSplitter {

    private SqlSplitter() {
    }

    public static List<String> split(String sqlScript) {
        return split(sqlScript, false);
    }

    /**
     * @param sqlScript                 SQL 脚本
     * @param standardConformingStrings 为 true 时（PostgreSQL / Huawei DWS / Presto），普通单引号字符串内 '\' 视为字面字符，
     *                                  仅 E'...' 字符串启用反斜杠转义；为 false 时（Spark / Hive / StarRocks）单引号内支持 \' 转义。
     */
    public static List<String> split(String sqlScript, boolean standardConformingStrings) {
        List<String> statements = new ArrayList<>();
        if (sqlScript == null || sqlScript.trim().isEmpty()) {
            return statements;
        }

        StringBuilder current = new StringBuilder();
        int len = sqlScript.length();
        boolean inSingleQuote = false;
        boolean singleQuoteBackslashEscape = false;
        boolean inDoubleQuote = false;
        boolean inBacktick = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;
        boolean hasEffectiveToken = false;
        String dollarQuoteTag = null;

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

            if (dollarQuoteTag != null) {
                if (c == '$' && sqlScript.startsWith(dollarQuoteTag, i)) {
                    current.append(dollarQuoteTag);
                    i += dollarQuoteTag.length() - 1;
                    dollarQuoteTag = null;
                } else {
                    current.append(c);
                }
                continue;
            }

            if (inSingleQuote) {
                current.append(c);
                if (singleQuoteBackslashEscape && c == '\\' && next != '\0') {
                    current.append(next);
                    i++;
                } else if (c == '\'' && next == '\'') {
                    current.append(next);
                    i++;
                } else if (c == '\'') {
                    inSingleQuote = false;
                    singleQuoteBackslashEscape = false;
                }
                continue;
            }

            if (inDoubleQuote) {
                current.append(c);
                if (!standardConformingStrings && c == '\\' && next != '\0') {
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

            // 检测 PG/DWS 美元符字符串开始（$$...$$ 或 $tag$...$tag$）
            if (c == '$') {
                String tag = matchDollarQuoteTag(sqlScript, i);
                if (tag != null) {
                    hasEffectiveToken = true;
                    dollarQuoteTag = tag;
                    current.append(tag);
                    i += tag.length() - 1;
                    continue;
                }
            }

            // 检测引号/反引号开始
            if (c == '\'') {
                hasEffectiveToken = true;
                inSingleQuote = true;
                boolean isEscapePrefix = i > 0
                        && (sqlScript.charAt(i - 1) == 'e' || sqlScript.charAt(i - 1) == 'E')
                        && (i == 1 || !isIdentChar(sqlScript.charAt(i - 2)));
                singleQuoteBackslashEscape = !standardConformingStrings || isEscapePrefix;
                current.append(c);
                continue;
            }
            if (c == '"') {
                hasEffectiveToken = true;
                inDoubleQuote = true;
                current.append(c);
                continue;
            }
            if (c == '`') {
                hasEffectiveToken = true;
                inBacktick = true;
                current.append(c);
                continue;
            }

            // 语句分隔符
            if (c == ';') {
                String stmt = current.toString().trim();
                if (!stmt.isEmpty() && hasEffectiveToken) {
                    statements.add(stmt);
                }
                current.setLength(0);
                hasEffectiveToken = false;
                continue;
            }

            if (!Character.isWhitespace(c)) {
                hasEffectiveToken = true;
            }
            current.append(c);
        }

        String tail = current.toString().trim();
        if (!tail.isEmpty() && hasEffectiveToken) {
            statements.add(tail);
        }
        return statements;
    }

    private static String matchDollarQuoteTag(String s, int start) {
        int len = s.length();
        if (start + 1 >= len || s.charAt(start) != '$') {
            return null;
        }
        if (s.charAt(start + 1) == '$') {
            return "$$";
        }
        char first = s.charAt(start + 1);
        if (!Character.isLetter(first) && first != '_') {
            return null;
        }
        int j = start + 2;
        while (j < len) {
            char ch = s.charAt(j);
            if (ch == '$') {
                return s.substring(start, j + 1);
            }
            if (!Character.isLetterOrDigit(ch) && ch != '_') {
                return null;
            }
            j++;
        }
        return null;
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }
}
