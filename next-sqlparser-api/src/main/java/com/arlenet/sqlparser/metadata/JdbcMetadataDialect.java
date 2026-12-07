package com.arlenet.sqlparser.metadata;

import com.arlenet.sqlparser.enums.DatabaseType;

import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Locale;

/**
 * JDBC DatabaseMetaData#getColumns 的 Catalog / Schema 参数映射策略
 */
public enum JdbcMetadataDialect {

    /**
     * 根据 JDBC URL、数据库产品名或 DatabaseType 自动识别映射策略
     */
    AUTO,

    /**
     * 将 SQL 中的 database 映射为 JDBC catalog，schemaPattern 置为 null。
     * 适用于：MySQL、MariaDB、StarRocks（内表）、Doris、ClickHouse 等。
     */
    CATALOG_AS_DATABASE,

    /**
     * 将 SQL 中的 database 映射为 JDBC schemaPattern，catalog 置为 null（使用当前连接库）。
     * 适用于：PostgreSQL、Huawei DWS (GaussDB)、openGauss、Oracle、DM、H2、Spark ThriftServer / HiveServer2 等。
     */
    SCHEMA_AS_DATABASE,

    /**
     * 完整传递三级 catalog 与 database（schemaPattern）。
     * 适用于：Presto、Trino、StarRocks 3.x External Catalog 等。
     */
    THREE_PART;

    /**
     * 解析实际生效的映射策略（将 AUTO 具化为具体策略）
     */
    public JdbcMetadataDialect resolve(DatabaseMetaData metaData, DatabaseType databaseType, String catalog) {
        if (this != AUTO) {
            return this;
        }
        // 若查询显式携带了非空 catalog，对于 StarRocks 3.x External Catalog / Presto 优先走三级映射
        boolean hasCatalog = catalog != null && !catalog.trim().isEmpty();

        String url = safeLower(getUrlQuietly(metaData));
        String product = safeLower(getProductQuietly(metaData));

        if (url.startsWith("jdbc:presto:") || url.startsWith("jdbc:trino:")
                || product.contains("presto") || product.contains("trino")) {
            return THREE_PART;
        }

        if (url.startsWith("jdbc:mysql:") || url.startsWith("jdbc:mariadb:") || url.startsWith("jdbc:clickhouse:")
                || product.contains("mysql") || product.contains("mariadb") || product.contains("starrocks")
                || product.contains("doris") || product.contains("clickhouse")) {
            if (hasCatalog && !"def".equals(catalog.trim().toLowerCase(Locale.ROOT))
                    && !"default_catalog".equals(catalog.trim().toLowerCase(Locale.ROOT))) {
                return THREE_PART;
            }
            return CATALOG_AS_DATABASE;
        }

        if (url.startsWith("jdbc:postgresql:") || url.startsWith("jdbc:gaussdb:") || url.startsWith("jdbc:opengauss:")
                || url.startsWith("jdbc:dws:") || url.startsWith("jdbc:hive2:") || url.startsWith("jdbc:kyuubi:")
                || url.startsWith("jdbc:oracle:") || url.startsWith("jdbc:dm:") || url.startsWith("jdbc:h2:")
                || product.contains("postgresql") || product.contains("gauss") || product.contains("hive")
                || product.contains("spark") || product.contains("oracle") || product.contains("h2")) {
            return SCHEMA_AS_DATABASE;
        }

        if (databaseType != null) {
            switch (databaseType) {
                case Presto:
                    return THREE_PART;
                case StarRocks:
                    return hasCatalog ? THREE_PART : CATALOG_AS_DATABASE;
                case HuaweiDWS:
                case Hive:
                case Spark:
                    return SCHEMA_AS_DATABASE;
                default:
                    break;
            }
        }

        return hasCatalog ? THREE_PART : SCHEMA_AS_DATABASE;
    }

    private static String getUrlQuietly(DatabaseMetaData metaData) {
        if (metaData == null) {
            return null;
        }
        try {
            return metaData.getURL();
        } catch (SQLException ignored) {
            return null;
        }
    }

    private static String getProductQuietly(DatabaseMetaData metaData) {
        if (metaData == null) {
            return null;
        }
        try {
            return metaData.getDatabaseProductName();
        } catch (SQLException ignored) {
            return null;
        }
    }

    private static String safeLower(String val) {
        return val == null ? "" : val.toLowerCase(Locale.ROOT);
    }
}
