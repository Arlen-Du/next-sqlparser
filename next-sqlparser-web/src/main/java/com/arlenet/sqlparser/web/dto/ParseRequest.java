package com.arlenet.sqlparser.web.dto;

import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * SQL 解析请求 DTO
 */
@Data
public class ParseRequest {
    private String engine;
    private String sql;
    private String defaultCatalog;
    private String defaultDatabase;
    /**
     * 手动注入方式一：JSON 表字段映射（Key 支持 table / db.table / catalog.db.table）
     */
    private Map<String, List<String>> metadata;
    /**
     * 手动注入方式二：CREATE TABLE DDL 建表语句脚本
     */
    private String ddlMetadata;
    /**
     * 动态注入方式三：JDBC 数据源实时读取元数据
     */
    private JdbcConfigDto jdbcConfig;
}
