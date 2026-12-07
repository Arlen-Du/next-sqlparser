package com.arlenet.sqlparser.metadata;

import com.arlenet.sqlparser.util.SqlSplitter;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 跨方言免依赖 DDL 表结构提取器
 * <p>
 * 支持从 Spark、Hive、StarRocks、Presto/Trino、Huawei DWS (PostgreSQL)、MySQL 等方言的
 * CREATE TABLE 语句脚本中提取三段式表名与有序字段列表（含 Hive/Spark PARTITIONED BY 分区列）。
 */
public final class DdlMetadataExtractor {

    private static final Set<String> CREATE_MODIFIERS = new HashSet<>(Arrays.asList(
            "OR", "REPLACE", "GLOBAL", "LOCAL", "TEMP", "TEMPORARY", "EXTERNAL",
            "UNLOGGED", "TRANSIENT", "VOLATILE", "MULTISET", "SET", "MANAGED",
            "DYNAMIC", "STREAMING", "HYBRID"
    ));

    private static final Set<String> TABLE_LEVEL_KEYWORDS = new HashSet<>(Arrays.asList(
            "CONSTRAINT", "UNIQUE", "CHECK", "FULLTEXT", "SPATIAL", "LIKE", "PERIOD", "SUPPLEMENTAL"
    ));

    private static final Set<String> TABLE_KEY_PREFIXES = new HashSet<>(Arrays.asList(
            "PRIMARY", "FOREIGN", "DUPLICATE", "AGGREGATE", "SORT", "SHARD", "CLUSTER", "DISTRIBUTE", "DISTRIBUTED"
    ));

    private static final Set<String> PARTITION_STRATEGY_KEYWORDS = new HashSet<>(Arrays.asList(
            "RANGE", "LIST", "HASH", "SYSTEM", "VALUES", "PARTITION"
    ));

    private DdlMetadataExtractor() {
    }

    @Getter
    @AllArgsConstructor
    public static final class TableSchema {
        private final String catalog;
        private final String database;
        private final String table;
        private final List<String> columns;
    }

    public static List<TableSchema> extract(String ddlScript) {
        return extract(ddlScript, null, null);
    }

    /**
     * 解析单条或多条 DDL 脚本，提取表定义列表
     *
     * @param ddlScript       DDL 脚本（支持 ; 分隔多条语句，以及 USE db / SET CURRENT_SCHEMA 上下文切换）
     * @param defaultCatalog  初始默认 Catalog（可为 null）
     * @param defaultDatabase 初始默认 Database / Schema（可为 null）
     * @return 提取出的表结构列表
     */
    public static List<TableSchema> extract(String ddlScript, String defaultCatalog, String defaultDatabase) {
        if (ddlScript == null || ddlScript.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<String> statements = SqlSplitter.split(ddlScript, false);
        if (statements.isEmpty()) {
            return Collections.emptyList();
        }

        String currentCatalog = trimToNull(defaultCatalog);
        String currentDatabase = trimToNull(defaultDatabase);
        List<TableSchema> results = new ArrayList<>();

        for (String stmt : statements) {
            List<Token> tokens = tokenize(stmt);
            if (tokens.isEmpty()) {
                continue;
            }
            String firstUpper = tokens.get(0).upper();
            if ("USE".equals(firstUpper)) {
                String[] updated = parseUseStatement(tokens, currentCatalog, currentDatabase);
                currentCatalog = updated[0];
                currentDatabase = updated[1];
            } else if ("SET".equals(firstUpper)) {
                String updatedSchema = parseSetSchemaStatement(tokens);
                if (updatedSchema != null) {
                    currentDatabase = updatedSchema;
                }
            } else if ("CREATE".equals(firstUpper)) {
                TableSchema schema = parseCreateTableStatement(tokens, currentCatalog, currentDatabase);
                if (schema != null && !schema.getColumns().isEmpty()) {
                    results.add(schema);
                }
            }
        }
        return results;
    }

    private static String[] parseUseStatement(List<Token> tokens, String curCatalog, String curDb) {
        int idx = 1;
        if (idx >= tokens.size()) {
            return new String[]{curCatalog, curDb};
        }
        String kw = tokens.get(idx).upper();
        if ("CATALOG".equals(kw) && idx + 1 < tokens.size()) {
            return new String[]{tokens.get(idx + 1).text, curDb};
        }
        if ("DATABASE".equals(kw) || "SCHEMA".equals(kw) || "NAMESPACE".equals(kw)) {
            idx++;
        }
        List<String> parts = readQualifiedName(tokens, idx, new int[1]);
        if (parts.size() >= 2) {
            return new String[]{parts.get(parts.size() - 2), parts.get(parts.size() - 1)};
        } else if (parts.size() == 1) {
            return new String[]{curCatalog, parts.get(0)};
        }
        return new String[]{curCatalog, curDb};
    }

    private static String parseSetSchemaStatement(List<Token> tokens) {
        int idx = 1;
        if (idx < tokens.size()) {
            String modifier = tokens.get(idx).upper();
            if ("SESSION".equals(modifier) || "LOCAL".equals(modifier)) {
                idx++;
            }
        }
        if (idx < tokens.size() && ("CURRENT_SCHEMA".equals(tokens.get(idx).upper())
                || "SCHEMA".equals(tokens.get(idx).upper()))) {
            idx++;
            if (idx < tokens.size() && ("=".equals(tokens.get(idx).text) || "TO".equals(tokens.get(idx).upper()))) {
                idx++;
            }
            if (idx < tokens.size() && !isPunctuation(tokens.get(idx).text)) {
                return tokens.get(idx).text;
            }
        }
        return null;
    }

    private static TableSchema parseCreateTableStatement(
            List<Token> tokens, String currentCatalog, String currentDatabase) {
        int idx = 1;
        while (idx < tokens.size() && CREATE_MODIFIERS.contains(tokens.get(idx).upper())) {
            idx++;
        }
        if (idx >= tokens.size() || !"TABLE".equals(tokens.get(idx).upper())) {
            return null;
        }
        idx++;

        // 跳过可选 IF NOT EXISTS
        if (idx + 2 < tokens.size()
                && "IF".equals(tokens.get(idx).upper())
                && "NOT".equals(tokens.get(idx + 1).upper())
                && "EXISTS".equals(tokens.get(idx + 2).upper())) {
            idx += 3;
        }

        int[] nextIdxHolder = new int[1];
        List<String> nameParts = readQualifiedName(tokens, idx, nextIdxHolder);
        if (nameParts.isEmpty()) {
            return null;
        }
        idx = nextIdxHolder[0];

        // 紧随表名之后的 Token 必须是左圆括号 '(' 才属于列定义区（避免误捕 WITH (...) 或 AS SELECT (...)）
        if (idx >= tokens.size() || !"(".equals(tokens.get(idx).text)) {
            return null;
        }

        int closeParenIdx = findMatchingParen(tokens, idx);
        if (closeParenIdx < 0) {
            return null;
        }

        Map<String, String> orderedColumns = new LinkedHashMap<>();
        List<List<Token>> colItems = splitTopLevelCommaItems(tokens, idx + 1, closeParenIdx);
        for (List<Token> item : colItems) {
            String colName = extractColumnNameFromDefinition(item);
            if (colName != null && !colName.isEmpty()) {
                String lower = colName.toLowerCase(Locale.ROOT);
                if (!orderedColumns.containsKey(lower)) {
                    orderedColumns.put(lower, colName);
                }
            }
        }

        // 扫描表定义尾部的 PARTITIONED BY (...)（Hive / Spark 分区列）
        extractPartitionedByColumns(tokens, closeParenIdx + 1, orderedColumns);

        if (orderedColumns.isEmpty()) {
            return null;
        }

        String catalog = currentCatalog;
        String database = currentDatabase;
        String table;
        if (nameParts.size() >= 3) {
            catalog = nameParts.get(nameParts.size() - 3);
            database = nameParts.get(nameParts.size() - 2);
            table = nameParts.get(nameParts.size() - 1);
        } else if (nameParts.size() == 2) {
            database = nameParts.get(0);
            table = nameParts.get(1);
        } else {
            table = nameParts.get(0);
        }

        return new TableSchema(catalog, database, table,
                Collections.unmodifiableList(new ArrayList<>(orderedColumns.values())));
    }

    private static void extractPartitionedByColumns(
            List<Token> tokens, int startIdx, Map<String, String> orderedColumns) {
        int depth = 0;
        for (int i = startIdx; i < tokens.size(); i++) {
            Token t = tokens.get(i);
            if ("(".equals(t.text)) {
                depth++;
                continue;
            }
            if (")".equals(t.text)) {
                if (depth > 0) {
                    depth--;
                }
                continue;
            }
            if (depth > 0) {
                continue;
            }
            // 遇到顶层 AS SELECT / AS WITH 停止扫描尾部子句
            if ("AS".equals(t.upper()) && i + 1 < tokens.size()) {
                String afterAs = tokens.get(i + 1).upper();
                if ("SELECT".equals(afterAs) || "WITH".equals(afterAs) || "(".equals(tokens.get(i + 1).text)) {
                    break;
                }
            }
            if ("PARTITIONED".equals(t.upper())
                    && i + 2 < tokens.size()
                    && "BY".equals(tokens.get(i + 1).upper())
                    && "(".equals(tokens.get(i + 2).text)) {
                int openIdx = i + 2;
                int closeIdx = findMatchingParen(tokens, openIdx);
                if (closeIdx > openIdx) {
                    List<List<Token>> partItems = splitTopLevelCommaItems(tokens, openIdx + 1, closeIdx);
                    for (List<Token> pItem : partItems) {
                        if (pItem.isEmpty()) {
                            continue;
                        }
                        Token p0 = pItem.get(0);
                        if (isPunctuation(p0.text)) {
                            continue;
                        }
                        if (!p0.quoted && PARTITION_STRATEGY_KEYWORDS.contains(p0.upper())) {
                            continue;
                        }
                        // 忽略 Iceberg / Spark V2 分区转换函数如 days(ts)、bucket(16, id)
                        if (pItem.size() > 1 && "(".equals(pItem.get(1).text)) {
                            continue;
                        }
                        String lower = p0.text.toLowerCase(Locale.ROOT);
                        if (!orderedColumns.containsKey(lower)) {
                            orderedColumns.put(lower, p0.text);
                        }
                    }
                    i = closeIdx;
                }
            }
        }
    }

    private static String extractColumnNameFromDefinition(List<Token> item) {
        if (item == null || item.isEmpty()) {
            return null;
        }
        Token first = item.get(0);
        if (isPunctuation(first.text)) {
            return null;
        }
        if (first.quoted) {
            return first.text;
        }

        String u0 = first.upper();
        String u1 = item.size() > 1 ? item.get(1).upper() : "";

        if (TABLE_LEVEL_KEYWORDS.contains(u0)) {
            return null;
        }
        if (TABLE_KEY_PREFIXES.contains(u0) && ("KEY".equals(u1) || "BY".equals(u1))) {
            return null;
        }
        if ("INDEX".equals(u0) || "KEY".equals(u0)) {
            if ("(".equals(u1) || "USING".equals(u1)) {
                return null;
            }
            for (int i = 1; i < item.size(); i++) {
                if (!item.get(i).quoted && "USING".equals(item.get(i).upper())) {
                    return null;
                }
            }
            if (item.size() >= 4 && "(".equals(item.get(2).text)) {
                // 区分 MySQL/StarRocks `KEY idx_uid (user_id)` 与普通列 `key VARCHAR(32)`
                Token insideParen = item.get(3);
                if (!isNumericLiteral(insideParen.text)) {
                    return null;
                }
            } else if ("INDEX".equals(u0)) {
                return null;
            }
        }
        return first.text;
    }

    private static boolean isNumericLiteral(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static List<List<Token>> splitTopLevelCommaItems(List<Token> tokens, int fromInclusive, int toExclusive) {
        List<List<Token>> items = new ArrayList<>();
        List<Token> current = new ArrayList<>();
        int parenDepth = 0;
        int angleDepth = 0;

        for (int i = fromInclusive; i < toExclusive; i++) {
            Token t = tokens.get(i);
            if ("(".equals(t.text)) {
                parenDepth++;
                current.add(t);
            } else if (")".equals(t.text)) {
                if (parenDepth > 0) {
                    parenDepth--;
                }
                current.add(t);
            } else if (parenDepth == 0 && "<".equals(t.text)) {
                angleDepth++;
                current.add(t);
            } else if (parenDepth == 0 && ">".equals(t.text) && angleDepth > 0) {
                angleDepth--;
                current.add(t);
            } else if (parenDepth == 0 && angleDepth == 0 && ",".equals(t.text)) {
                if (!current.isEmpty()) {
                    items.add(current);
                    current = new ArrayList<>();
                }
            } else {
                current.add(t);
            }
        }
        if (!current.isEmpty()) {
            items.add(current);
        }
        return items;
    }

    private static int findMatchingParen(List<Token> tokens, int openIdx) {
        int depth = 0;
        for (int i = openIdx; i < tokens.size(); i++) {
            String txt = tokens.get(i).text;
            if ("(".equals(txt)) {
                depth++;
            } else if (")".equals(txt)) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static List<String> readQualifiedName(List<Token> tokens, int startIdx, int[] nextIdxOut) {
        List<String> parts = new ArrayList<>();
        int idx = startIdx;
        while (idx < tokens.size()) {
            Token t = tokens.get(idx);
            if (isPunctuation(t.text)) {
                break;
            }
            parts.add(t.text);
            idx++;
            if (idx < tokens.size() && ".".equals(tokens.get(idx).text)) {
                idx++;
            } else {
                break;
            }
        }
        nextIdxOut[0] = idx;
        return parts;
    }

    private static boolean isPunctuation(String s) {
        return s.length() == 1 && "(),.<>=;:".indexOf(s.charAt(0)) >= 0;
    }

    private static List<Token> tokenize(String sql) {
        List<Token> tokens = new ArrayList<>();
        int len = sql.length();
        int i = 0;
        while (i < len) {
            char c = sql.charAt(i);
            char next = (i + 1 < len) ? sql.charAt(i + 1) : '\0';

            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            // 单行注释 -- 或 #
            if ((c == '-' && next == '-') || c == '#') {
                i += (c == '#') ? 1 : 2;
                while (i < len && sql.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            // 块注释 /* ... */
            if (c == '/' && next == '*') {
                i += 2;
                while (i < len) {
                    if (sql.charAt(i) == '*' && (i + 1 < len) && sql.charAt(i + 1) == '/') {
                        i += 2;
                        break;
                    }
                    i++;
                }
                continue;
            }
            // 引号/反引号/方括号包裹的字符串或标识符
            if (c == '\'' || c == '"' || c == '`' || c == '[') {
                char closeChar = (c == '[') ? ']' : c;
                StringBuilder sb = new StringBuilder();
                i++;
                while (i < len) {
                    char ch = sql.charAt(i);
                    char nx = (i + 1 < len) ? sql.charAt(i + 1) : '\0';
                    if (c == '\'' && ch == '\\' && nx != '\0') {
                        sb.append(nx);
                        i += 2;
                        continue;
                    }
                    if (ch == closeChar && nx == closeChar && closeChar != ']') {
                        sb.append(closeChar);
                        i += 2;
                        continue;
                    }
                    if (ch == closeChar) {
                        i++;
                        break;
                    }
                    sb.append(ch);
                    i++;
                }
                tokens.add(new Token(sb.toString(), true));
                continue;
            }
            // 单字符分隔符
            if ("(),.<>=;:".indexOf(c) >= 0) {
                tokens.add(new Token(String.valueOf(c), false));
                i++;
                continue;
            }
            // 普通词法单元
            int start = i;
            while (i < len) {
                char ch = sql.charAt(i);
                char nx = (i + 1 < len) ? sql.charAt(i + 1) : '\0';
                if (Character.isWhitespace(ch)
                        || ch == '\'' || ch == '"' || ch == '`' || ch == '[' || ch == '#'
                        || (ch == '-' && nx == '-')
                        || (ch == '/' && nx == '*')
                        || "(),.<>=;:".indexOf(ch) >= 0) {
                    break;
                }
                i++;
            }
            tokens.add(new Token(sql.substring(start, i), false));
        }
        return tokens;
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String trimmed = InMemoryMetadataProvider.cleanIdentifier(s);
        return (trimmed == null || trimmed.isEmpty()) ? null : trimmed;
    }

    private static final class Token {
        final String text;
        final boolean quoted;

        Token(String text, boolean quoted) {
            this.text = text;
            this.quoted = quoted;
        }

        String upper() {
            return text.toUpperCase(Locale.ROOT);
        }
    }
}
