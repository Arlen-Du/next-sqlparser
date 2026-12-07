package com.arlenet.sqlparser.web.dto;

import lombok.Data;

/**
 * Web 端 JDBC 元数据连接配置 DTO
 */
@Data
public class JdbcConfigDto {
    private boolean enabled;
    private String url;
    private String username;
    private String password;
    private String driverClassName;
    /**
     * Catalog/Schema 映射策略：AUTO / CATALOG_AS_DATABASE / SCHEMA_AS_DATABASE / THREE_PART
     */
    private String dialect;
}
