package com.arlenet.sqlparser.metadata;

import com.arlenet.sqlparser.api.MetadataProvider;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存手动元数据提供者（线程安全）
 * <p>
 * 支持通过流式 Builder、动态 API、Map 映射或跨方言 CREATE TABLE DDL 脚本注册表结构，
 * 并采用“三级精确 -> 二级库表 -> 一级未限定裸表”防串表分层查找规则。
 */
public class InMemoryMetadataProvider implements MetadataProvider {

    private final boolean caseSensitive;
    private final Map<String, List<String>> threePartTables = new ConcurrentHashMap<>();
    private final Map<String, List<String>> twoPartTables = new ConcurrentHashMap<>();
    private final Map<String, List<String>> bareTables = new ConcurrentHashMap<>();

    public InMemoryMetadataProvider() {
        this(false);
    }

    public InMemoryMetadataProvider(boolean caseSensitive) {
        this.caseSensitive = caseSensitive;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static InMemoryMetadataProvider fromMap(Map<String, List<String>> tableColumnsMap) {
        InMemoryMetadataProvider provider = new InMemoryMetadataProvider();
        provider.registerAll(tableColumnsMap);
        return provider;
    }

    public static InMemoryMetadataProvider fromDdl(String ddlScript) {
        return fromDdl(ddlScript, null, null);
    }

    public static InMemoryMetadataProvider fromDdl(String ddlScript, String defaultCatalog, String defaultDatabase) {
        InMemoryMetadataProvider provider = new InMemoryMetadataProvider();
        provider.registerDdl(ddlScript, defaultCatalog, defaultDatabase);
        return provider;
    }

    /**
     * 按表名或点号分隔的限定表名注册字段（支持 table、db.table、catalog.db.table 及反引号/双引号包裹）
     */
    public InMemoryMetadataProvider registerTable(String qualifiedTableName, String... columns) {
        return registerQualifiedTable(qualifiedTableName, columns == null ? null : Arrays.asList(columns));
    }

    public InMemoryMetadataProvider registerTable(String qualifiedTableName, Collection<String> columns) {
        return registerQualifiedTable(qualifiedTableName, columns);
    }

    /**
     * 注册二级表字段（database, table）
     */
    public InMemoryMetadataProvider registerTable(String database, String table, Collection<String> columns) {
        return registerTable(null, database, table, columns);
    }

    /**
     * 注册三级表字段（catalog, database, table）
     */
    public InMemoryMetadataProvider registerTable(
            String catalog, String database, String table, Collection<String> columns) {
        String normTable = normalizeKeyPart(table);
        if (normTable == null || columns == null) {
            return this;
        }
        List<String> cleanedCols = cleanColumns(columns);
        if (cleanedCols.isEmpty()) {
            return this;
        }
        String normCat = normalizeKeyPart(catalog);
        String normDb = normalizeKeyPart(database);

        if (normCat != null && normDb != null) {
            threePartTables.put(normCat + "." + normDb + "." + normTable, cleanedCols);
        } else if (normDb != null) {
            twoPartTables.put(normDb + "." + normTable, cleanedCols);
        } else {
            bareTables.put(normTable, cleanedCols);
        }
        return this;
    }

    /**
     * 按点号分隔的限定表名注册（支持 table、db.table、catalog.db.table 及反引号/双引号包裹）
     */
    public InMemoryMetadataProvider registerQualifiedTable(String qualifiedTableName, String... columns) {
        return registerQualifiedTable(qualifiedTableName, columns == null ? null : Arrays.asList(columns));
    }

    public InMemoryMetadataProvider registerQualifiedTable(String qualifiedTableName, Collection<String> columns) {
        if (qualifiedTableName == null || qualifiedTableName.trim().isEmpty()) {
            return this;
        }
        List<String> parts = splitQualifiedName(qualifiedTableName);
        if (parts.isEmpty()) {
            return this;
        }
        if (parts.size() >= 3) {
            return registerTable(
                    parts.get(parts.size() - 3),
                    parts.get(parts.size() - 2),
                    parts.get(parts.size() - 1),
                    columns);
        } else if (parts.size() == 2) {
            return registerTable(null, parts.get(0), parts.get(1), columns);
        } else {
            return registerTable(null, null, parts.get(0), columns);
        }
    }

    /**
     * 批量导入表结构 Map（Key 支持 table / db.table / catalog.db.table）
     */
    public InMemoryMetadataProvider registerAll(Map<String, ? extends Collection<String>> tableColumnsMap) {
        if (tableColumnsMap == null || tableColumnsMap.isEmpty()) {
            return this;
        }
        for (Map.Entry<String, ? extends Collection<String>> entry : tableColumnsMap.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                registerQualifiedTable(entry.getKey(), entry.getValue());
            }
        }
        return this;
    }

    /**
     * 解析并注册 CREATE TABLE DDL 脚本中的表结构
     */
    public InMemoryMetadataProvider registerDdl(String ddlScript) {
        return registerDdl(ddlScript, null, null);
    }

    public InMemoryMetadataProvider registerDdl(String ddlScript, String defaultCatalog, String defaultDatabase) {
        List<DdlMetadataExtractor.TableSchema> schemas =
                DdlMetadataExtractor.extract(ddlScript, defaultCatalog, defaultDatabase);
        for (DdlMetadataExtractor.TableSchema s : schemas) {
            registerTable(s.getCatalog(), s.getDatabase(), s.getTable(), s.getColumns());
        }
        return this;
    }

    /**
     * 移除已注册的表结构
     */
    public void removeTable(String catalog, String database, String table) {
        String normTable = normalizeKeyPart(table);
        if (normTable == null) {
            return;
        }
        String normCat = normalizeKeyPart(catalog);
        String normDb = normalizeKeyPart(database);
        if (normCat != null && normDb != null) {
            threePartTables.remove(normCat + "." + normDb + "." + normTable);
        } else if (normDb != null) {
            twoPartTables.remove(normDb + "." + normTable);
        } else {
            bareTables.remove(normTable);
        }
    }

    public void clear() {
        threePartTables.clear();
        twoPartTables.clear();
        bareTables.clear();
    }

    public boolean isEmpty() {
        return threePartTables.isEmpty() && twoPartTables.isEmpty() && bareTables.isEmpty();
    }

    public int tableCount() {
        return threePartTables.size() + twoPartTables.size() + bareTables.size();
    }

    @Override
    public List<String> getTableColumns(String catalog, String database, String table) {
        String normTable = normalizeKeyPart(table);
        if (normTable == null) {
            return Collections.emptyList();
        }
        String normCat = normalizeKeyPart(catalog);
        String normDb = normalizeKeyPart(database);

        if (normCat != null && normDb != null) {
            List<String> exact = threePartTables.get(normCat + "." + normDb + "." + normTable);
            if (exact != null) {
                return exact;
            }
        }
        if (normDb != null) {
            List<String> twoPart = twoPartTables.get(normDb + "." + normTable);
            if (twoPart != null) {
                return twoPart;
            }
        }
        List<String> bare = bareTables.get(normTable);
        return bare != null ? bare : Collections.emptyList();
    }

    private String normalizeKeyPart(String raw) {
        String cleaned = cleanIdentifier(raw);
        if (cleaned == null || cleaned.isEmpty()) {
            return null;
        }
        return caseSensitive ? cleaned : cleaned.toLowerCase(Locale.ROOT);
    }

    private static List<String> cleanColumns(Collection<String> rawCols) {
        List<String> list = new ArrayList<>(rawCols.size());
        for (String col : rawCols) {
            String cleaned = cleanIdentifier(col);
            if (cleaned != null && !cleaned.isEmpty()) {
                list.add(cleaned);
            }
        }
        return list.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(list);
    }

    static List<String> splitQualifiedName(String qualified) {
        List<String> parts = new ArrayList<>(3);
        StringBuilder current = new StringBuilder();
        char quoteChar = '\0';
        int len = qualified.length();
        for (int i = 0; i < len; i++) {
            char c = qualified.charAt(i);
            if (quoteChar != '\0') {
                if (c == quoteChar) {
                    quoteChar = '\0';
                } else {
                    current.append(c);
                }
            } else if (c == '`' || c == '"' || c == '\'') {
                quoteChar = c;
            } else if (c == '[') {
                quoteChar = ']';
            } else if (c == '.') {
                String p = cleanIdentifier(current.toString());
                if (p != null && !p.isEmpty()) {
                    parts.add(p);
                }
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        String last = cleanIdentifier(current.toString());
        if (last != null && !last.isEmpty()) {
            parts.add(last);
        }
        return parts;
    }

    static String cleanIdentifier(String ident) {
        if (ident == null) {
            return null;
        }
        String s = ident.trim();
        while (s.length() >= 2) {
            char first = s.charAt(0);
            char last = s.charAt(s.length() - 1);
            if ((first == '`' && last == '`')
                    || (first == '"' && last == '"')
                    || (first == '\'' && last == '\'')
                    || (first == '[' && last == ']')) {
                s = s.substring(1, s.length() - 1).trim();
            } else {
                break;
            }
        }
        return s.isEmpty() ? null : s;
    }

    public static final class Builder {
        private boolean caseSensitive = false;
        private final List<BuilderRegistration> registrations = new ArrayList<>();

        public Builder caseSensitive(boolean caseSensitive) {
            this.caseSensitive = caseSensitive;
            return this;
        }

        /**
         * 按表名或限定表名（table / db.table / catalog.db.table）添加表字段
         */
        public Builder addTable(String qualifiedTableName, String... columns) {
            final List<String> cols = columns == null ? Collections.emptyList() : Arrays.asList(columns);
            return addQualifiedTable(qualifiedTableName, cols);
        }

        public Builder addTable(String qualifiedTableName, Collection<String> columns) {
            return addQualifiedTable(qualifiedTableName, columns);
        }

        public Builder addTable(String database, String table, Collection<String> columns) {
            return addTable(null, database, table, columns);
        }

        public Builder addTable(String catalog, String database, String table, Collection<String> columns) {
            final List<String> copy = columns == null ? Collections.emptyList() : new ArrayList<>(columns);
            registrations.add(p -> p.registerTable(catalog, database, table, copy));
            return this;
        }

        public Builder addQualifiedTable(String qualifiedTableName, String... columns) {
            final List<String> cols = columns == null ? Collections.emptyList() : Arrays.asList(columns);
            return addQualifiedTable(qualifiedTableName, cols);
        }

        public Builder addQualifiedTable(String qualifiedTableName, Collection<String> columns) {
            final List<String> copy = columns == null ? Collections.emptyList() : new ArrayList<>(columns);
            registrations.add(p -> p.registerQualifiedTable(qualifiedTableName, copy));
            return this;
        }

        public Builder addAll(Map<String, ? extends Collection<String>> tableColumnsMap) {
            if (tableColumnsMap != null && !tableColumnsMap.isEmpty()) {
                registrations.add(p -> p.registerAll(tableColumnsMap));
            }
            return this;
        }

        public Builder addDdl(String ddlScript) {
            return addDdl(ddlScript, null, null);
        }

        public Builder addDdl(String ddlScript, String defaultCatalog, String defaultDatabase) {
            registrations.add(p -> p.registerDdl(ddlScript, defaultCatalog, defaultDatabase));
            return this;
        }

        public InMemoryMetadataProvider build() {
            InMemoryMetadataProvider provider = new InMemoryMetadataProvider(caseSensitive);
            for (BuilderRegistration reg : registrations) {
                reg.apply(provider);
            }
            return provider;
        }

        @FunctionalInterface
        private interface BuilderRegistration {
            void apply(InMemoryMetadataProvider provider);
        }
    }
}
