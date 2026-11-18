package com.arlenet.sqlparser.api;

import java.util.List;

/**
 * 元数据提供者接口（可选注入到 Environment 中）
 * 用于在解析 SELECT *、无列名 INSERT 或无表前缀字段时提供真实表结构信息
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
}
