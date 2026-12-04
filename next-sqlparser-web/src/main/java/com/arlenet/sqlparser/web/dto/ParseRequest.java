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
    private Map<String, List<String>> metadata;
}
