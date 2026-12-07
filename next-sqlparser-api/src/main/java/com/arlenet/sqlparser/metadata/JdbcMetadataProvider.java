package com.arlenet.sqlparser.metadata;

import com.arlenet.sqlparser.api.MetadataProvider;
import com.arlenet.sqlparser.enums.DatabaseType;
import com.arlenet.sqlparser.exception.MetadataException;
import lombok.AllArgsConstructor;
import lombok.Getter;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 基于标准 JDBC DatabaseMetaData#getColumns 的表元数据提供者
 * <p>
 * 特性：
 * <ul>
 *     <li>自动适配多引擎 Catalog / Schema 参数映射（MySQL/StarRocks、PostgreSQL/Huawei DWS、Hive/Spark、Presto/Trino）</li>
 *     <li>对表名与库名中的 '_' / '%' 通配符自动转义，并二次复核返回行表名，彻底杜绝串表</li>
 *     <li>支持未加引号标识符大小写存储自适应（大写库如 Oracle/H2，小写库如 PG/DWS）</li>
 *     <li>默认内置线程安全 TTL + LRU 缓存（异常自动安全降级且不污染负缓存）</li>
 * </ul>
 */
public class JdbcMetadataProvider implements MetadataProvider {

    private final ConnectionSupplier connectionSupplier;
    private final DatabaseType databaseType;
    private final JdbcMetadataDialect dialect;
    private final boolean failOnError;
    private final Consumer<SQLException> errorHandler;
    private final CachingMetadataProvider cacheWrapper;

    private JdbcMetadataProvider(Builder builder) {
        this.connectionSupplier = Objects.requireNonNull(builder.connectionSupplier, "connectionSupplier must not be null");
        this.databaseType = builder.databaseType;
        this.dialect = builder.dialect != null ? builder.dialect : JdbcMetadataDialect.AUTO;
        this.failOnError = builder.failOnError;
        this.errorHandler = builder.errorHandler;
        if (builder.cacheEnabled) {
            this.cacheWrapper = new CachingMetadataProvider(
                    this::fetchColumnsOrThrow,
                    builder.cacheTtlMillis,
                    builder.cacheMaxSize,
                    builder.cacheEmptyResult,
                    false);
        } else {
            this.cacheWrapper = null;
        }
    }

    public static Builder builder(DataSource dataSource) {
        return new Builder(ConnectionSupplier.of(dataSource));
    }

    public static Builder builder(String url, String username, String password) {
        return new Builder(ConnectionSupplier.of(url, username, password));
    }

    public static Builder builder(ConnectionSupplier connectionSupplier) {
        return new Builder(connectionSupplier);
    }

    @Getter
    @AllArgsConstructor
    public static final class ConnectionInfo {
        private final String databaseProductName;
        private final String databaseProductVersion;
        private final String driverName;
        private final String url;
        private final JdbcMetadataDialect resolvedDialect;
    }

    /**
     * 测试数据库连接并返回数据库元数据摘要信息
     */
    public ConnectionInfo testConnection() throws SQLException {
        try (Connection conn = connectionSupplier.getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            JdbcMetadataDialect resolved = dialect.resolve(meta, databaseType, null);
            return new ConnectionInfo(
                    safeCall(meta::getDatabaseProductName),
                    safeCall(meta::getDatabaseProductVersion),
                    safeCall(meta::getDriverName),
                    safeCall(meta::getURL),
                    resolved);
        }
    }

    /**
     * 清空内置缓存
     */
    public void clearCache() {
        if (cacheWrapper != null) {
            cacheWrapper.clearCache();
        }
    }

    /**
     * 失效单张表的缓存
     */
    public void invalidateCache(String catalog, String database, String table) {
        if (cacheWrapper != null) {
            cacheWrapper.invalidate(catalog, database, table);
        }
    }

    @Override
    public List<String> getTableColumns(String catalog, String database, String table) {
        String cleanedTable = InMemoryMetadataProvider.cleanIdentifier(table);
        if (cleanedTable == null || cleanedTable.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            if (cacheWrapper != null) {
                return cacheWrapper.getTableColumns(catalog, database, cleanedTable);
            }
            return fetchColumnsOrThrow(catalog, database, cleanedTable);
        } catch (MetadataException ex) {
            Throwable cause = ex.getCause();
            if (errorHandler != null && cause instanceof SQLException) {
                errorHandler.accept((SQLException) cause);
            }
            if (failOnError) {
                throw ex;
            }
            return Collections.emptyList();
        }
    }

    private List<String> fetchColumnsOrThrow(String rawCatalog, String rawDatabase, String rawTable) {
        String cat = InMemoryMetadataProvider.cleanIdentifier(rawCatalog);
        String db = InMemoryMetadataProvider.cleanIdentifier(rawDatabase);
        String tbl = InMemoryMetadataProvider.cleanIdentifier(rawTable);
        if (tbl == null || tbl.isEmpty()) {
            return Collections.emptyList();
        }

        try (Connection conn = connectionSupplier.getConnection()) {
            DatabaseMetaData metaData = conn.getMetaData();
            JdbcMetadataDialect effectiveDialect = dialect.resolve(metaData, databaseType, cat);

            String targetCatalog;
            String targetSchema;
            switch (effectiveDialect) {
                case CATALOG_AS_DATABASE:
                    targetCatalog = (db != null && !db.isEmpty()) ? db : getCatalogQuietly(conn);
                    targetSchema = null;
                    break;
                case THREE_PART:
                    targetCatalog = (cat != null && !cat.isEmpty()) ? cat : getCatalogQuietly(conn);
                    targetSchema = (db != null && !db.isEmpty()) ? db : getSchemaQuietly(conn);
                    break;
                case SCHEMA_AS_DATABASE:
                default:
                    targetCatalog = null;
                    targetSchema = (db != null && !db.isEmpty()) ? db : getSchemaQuietly(conn);
                    break;
            }

            List<String> cols = queryColumnsOnce(metaData, targetCatalog, targetSchema, tbl);
            if (!cols.isEmpty()) {
                return cols;
            }

            // 未命中时，根据数据库标识符大小写存储规则自适应重试
            if (storesUpperCaseQuietly(metaData)) {
                String uCat = toUpper(targetCatalog);
                String uSchem = toUpper(targetSchema);
                String uTbl = toUpper(tbl);
                if (!Objects.equals(uCat, targetCatalog)
                        || !Objects.equals(uSchem, targetSchema)
                        || !Objects.equals(uTbl, tbl)) {
                    cols = queryColumnsOnce(metaData, uCat, uSchem, uTbl);
                    if (!cols.isEmpty()) {
                        return cols;
                    }
                }
            } else if (storesLowerCaseQuietly(metaData)) {
                String lCat = toLower(targetCatalog);
                String lSchem = toLower(targetSchema);
                String lTbl = toLower(tbl);
                if (!Objects.equals(lCat, targetCatalog)
                        || !Objects.equals(lSchem, targetSchema)
                        || !Objects.equals(lTbl, tbl)) {
                    cols = queryColumnsOnce(metaData, lCat, lSchem, lTbl);
                    if (!cols.isEmpty()) {
                        return cols;
                    }
                }
            }

            return Collections.emptyList();
        } catch (SQLException e) {
            throw new MetadataException("Failed to load JDBC metadata for table: " + tbl, e);
        }
    }

    private List<String> queryColumnsOnce(
            DatabaseMetaData metaData,
            String targetCatalog,
            String targetSchema,
            String targetTable) throws SQLException {
        String escape = getSearchEscapeQuietly(metaData);
        String schemaPattern = escapeLikePattern(targetSchema, escape);
        String tablePattern = escapeLikePattern(targetTable, escape);

        List<OrdinalColumn> rows = new ArrayList<>();
        int fetchIndex = 0;
        try (ResultSet rs = metaData.getColumns(targetCatalog, schemaPattern, tablePattern, "%")) {
            if (rs == null) {
                return Collections.emptyList();
            }
            while (rs.next()) {
                String rowTable = rs.getString("TABLE_NAME");
                if (rowTable == null || !rowTable.equalsIgnoreCase(targetTable)) {
                    continue;
                }
                if (targetSchema != null) {
                    String rowSchema = rs.getString("TABLE_SCHEM");
                    if (rowSchema != null && !rowSchema.isEmpty() && !rowSchema.equalsIgnoreCase(targetSchema)) {
                        continue;
                    }
                }
                if (targetCatalog != null) {
                    String rowCatalog = rs.getString("TABLE_CAT");
                    if (rowCatalog != null && !rowCatalog.isEmpty() && !rowCatalog.equalsIgnoreCase(targetCatalog)) {
                        continue;
                    }
                }
                String colName = rs.getString("COLUMN_NAME");
                if (colName == null || colName.trim().isEmpty()) {
                    continue;
                }
                int ordinal = 0;
                try {
                    ordinal = rs.getInt("ORDINAL_POSITION");
                } catch (SQLException ignored) {
                }
                rows.add(new OrdinalColumn(ordinal, fetchIndex++, colName.trim()));
            }
        }

        if (rows.isEmpty()) {
            return Collections.emptyList();
        }

        rows.sort(Comparator.comparingInt((OrdinalColumn c) -> c.ordinal)
                .thenComparingInt(c -> c.fetchIndex));

        Set<String> seenLower = new LinkedHashSet<>();
        List<String> ordered = new ArrayList<>(rows.size());
        for (OrdinalColumn col : rows) {
            String lower = col.name.toLowerCase(Locale.ROOT);
            if (seenLower.add(lower)) {
                ordered.add(col.name);
            }
        }
        return Collections.unmodifiableList(ordered);
    }

    static String escapeLikePattern(String identifier, String escape) {
        if (identifier == null || escape == null || escape.isEmpty()) {
            return identifier;
        }
        StringBuilder sb = new StringBuilder(identifier.length() + 4);
        for (int i = 0; i < identifier.length(); i++) {
            char c = identifier.charAt(i);
            if (c == '_' || c == '%') {
                sb.append(escape);
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static String getSearchEscapeQuietly(DatabaseMetaData metaData) {
        try {
            return metaData.getSearchStringEscape();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String getCatalogQuietly(Connection conn) {
        try {
            String cat = conn.getCatalog();
            return (cat == null || cat.trim().isEmpty()) ? null : cat.trim();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String getSchemaQuietly(Connection conn) {
        try {
            String schema = conn.getSchema();
            return (schema == null || schema.trim().isEmpty()) ? null : schema.trim();
        } catch (Throwable ignored) {
            // 部分老版本 Hive JDBC 驱动未实现 getSchema() 会抛 SQLFeatureNotSupportedException / AbstractMethodError
            return null;
        }
    }

    private static boolean storesUpperCaseQuietly(DatabaseMetaData metaData) {
        try {
            return metaData.storesUpperCaseIdentifiers();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean storesLowerCaseQuietly(DatabaseMetaData metaData) {
        try {
            return metaData.storesLowerCaseIdentifiers();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String toUpper(String s) {
        return s == null ? null : s.toUpperCase(Locale.ROOT);
    }

    private static String toLower(String s) {
        return s == null ? null : s.toLowerCase(Locale.ROOT);
    }

    @FunctionalInterface
    private interface SqlStringSupplier {
        String get() throws SQLException;
    }

    private static String safeCall(SqlStringSupplier supplier) {
        try {
            return supplier.get();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final class OrdinalColumn {
        final int ordinal;
        final int fetchIndex;
        final String name;

        OrdinalColumn(int ordinal, int fetchIndex, String name) {
            this.ordinal = ordinal;
            this.fetchIndex = fetchIndex;
            this.name = name;
        }
    }

    public static final class Builder {
        private final ConnectionSupplier connectionSupplier;
        private DatabaseType databaseType;
        private JdbcMetadataDialect dialect = JdbcMetadataDialect.AUTO;
        private boolean cacheEnabled = true;
        private long cacheTtlMillis = CachingMetadataProvider.DEFAULT_TTL_MILLIS;
        private int cacheMaxSize = CachingMetadataProvider.DEFAULT_MAX_SIZE;
        private boolean cacheEmptyResult = true;
        private boolean failOnError = false;
        private Consumer<SQLException> errorHandler;

        private Builder(ConnectionSupplier connectionSupplier) {
            this.connectionSupplier = Objects.requireNonNull(connectionSupplier, "connectionSupplier must not be null");
        }

        public Builder databaseType(DatabaseType databaseType) {
            this.databaseType = databaseType;
            return this;
        }

        public Builder dialect(JdbcMetadataDialect dialect) {
            this.dialect = dialect != null ? dialect : JdbcMetadataDialect.AUTO;
            return this;
        }

        public Builder cacheEnabled(boolean cacheEnabled) {
            this.cacheEnabled = cacheEnabled;
            return this;
        }

        public Builder disableCache() {
            this.cacheEnabled = false;
            return this;
        }

        public Builder cacheTtl(Duration ttl) {
            this.cacheTtlMillis = ttl == null ? 0L : ttl.toMillis();
            return this;
        }

        public Builder cacheTtlMillis(long cacheTtlMillis) {
            this.cacheTtlMillis = cacheTtlMillis;
            return this;
        }

        public Builder cacheMaxSize(int cacheMaxSize) {
            this.cacheMaxSize = cacheMaxSize;
            return this;
        }

        public Builder cacheEmptyResult(boolean cacheEmptyResult) {
            this.cacheEmptyResult = cacheEmptyResult;
            return this;
        }

        public Builder failOnError(boolean failOnError) {
            this.failOnError = failOnError;
            return this;
        }

        public Builder errorHandler(Consumer<SQLException> errorHandler) {
            this.errorHandler = errorHandler;
            return this;
        }

        public JdbcMetadataProvider build() {
            return new JdbcMetadataProvider(this);
        }
    }
}
