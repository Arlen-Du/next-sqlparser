package com.arlenet.sqlparser.api;

import com.arlenet.sqlparser.metadata.CachingMetadataProvider;
import com.arlenet.sqlparser.metadata.CompositeMetadataProvider;
import com.arlenet.sqlparser.metadata.ConnectionSupplier;
import com.arlenet.sqlparser.metadata.InMemoryMetadataProvider;
import com.arlenet.sqlparser.metadata.JdbcMetadataProvider;

import javax.sql.DataSource;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 元数据提供者接口（可选注入到 Environment 中）
 * <p>
 * 用于在解析 SELECT *、无列名 INSERT 或无表前缀字段时提供真实表结构信息。
 * 支持自定义函数式实现、内存手动注册（{@link #inMemory()} / {@link #ofMap(Map)} / {@link #ofDdl(String)}）、
 * JDBC 数据源实时获取（{@link #jdbc(DataSource)}）以及责任链组合（{@link #orElse(MetadataProvider)}）。
 */
@FunctionalInterface
public interface MetadataProvider {

    /**
     * 获取指定表的有序字段名列表
     *
     * @param catalog  目录名（可能为 null）
     * @param database 数据库名（可能为 null）
     * @param table    表名
     * @return 字段名列表，未知时返回空列表或 null
     */
    List<String> getTableColumns(String catalog, String database, String table);

    /**
     * 当前提供者未命中（返回 null 或空列表）时，自动穿透到 fallback 提供者查询
     */
    default MetadataProvider orElse(MetadataProvider fallback) {
        if (fallback == null) {
            return this;
        }
        return new CompositeMetadataProvider(this, fallback);
    }

    /**
     * 为当前提供者包装一层线程安全内存缓存
     */
    default CachingMetadataProvider cached() {
        if (this instanceof CachingMetadataProvider) {
            return (CachingMetadataProvider) this;
        }
        return new CachingMetadataProvider(this);
    }

    /**
     * 构建内存手动元数据提供者
     */
    static InMemoryMetadataProvider.Builder inMemory() {
        return InMemoryMetadataProvider.builder();
    }

    /**
     * 从表字段映射 Map 构建内存元数据提供者（Key 支持 table / db.table / catalog.db.table）
     */
    static InMemoryMetadataProvider ofMap(Map<String, ? extends Collection<String>> tableColumnsMap) {
        InMemoryMetadataProvider provider = new InMemoryMetadataProvider();
        provider.registerAll(tableColumnsMap);
        return provider;
    }

    /**
     * 从 CREATE TABLE DDL 脚本解析构建内存元数据提供者
     */
    static InMemoryMetadataProvider ofDdl(String ddlScript) {
        return InMemoryMetadataProvider.fromDdl(ddlScript);
    }

    /**
     * 从 CREATE TABLE DDL 脚本解析构建内存元数据提供者（指定初始默认 Catalog 与 Database）
     */
    static InMemoryMetadataProvider ofDdl(String ddlScript, String defaultCatalog, String defaultDatabase) {
        return InMemoryMetadataProvider.fromDdl(ddlScript, defaultCatalog, defaultDatabase);
    }

    /**
     * 基于 DataSource 构建 JDBC 元数据提供者
     */
    static JdbcMetadataProvider.Builder jdbc(DataSource dataSource) {
        return JdbcMetadataProvider.builder(dataSource);
    }

    /**
     * 基于 JDBC URL 与账密构建 JDBC 元数据提供者
     */
    static JdbcMetadataProvider.Builder jdbc(String url, String username, String password) {
        return JdbcMetadataProvider.builder(url, username, password);
    }

    /**
     * 基于自定义连接供应器构建 JDBC 元数据提供者
     */
    static JdbcMetadataProvider.Builder jdbc(ConnectionSupplier connectionSupplier) {
        return JdbcMetadataProvider.builder(connectionSupplier);
    }

    /**
     * 按顺序组合多个元数据提供者（返回首个非空结果）
     */
    static CompositeMetadataProvider composite(MetadataProvider... providers) {
        return new CompositeMetadataProvider(providers);
    }
}
