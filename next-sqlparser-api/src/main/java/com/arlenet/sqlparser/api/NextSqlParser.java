package com.arlenet.sqlparser.api;

import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.data.SqlLineageResult;
import com.arlenet.sqlparser.enums.DatabaseType;

import java.util.List;

/**
 * SQL 解析器核心接口
 */
public interface NextSqlParser {

    /**
     * 当前解析器支持的数据库类型
     */
    default DatabaseType getDatabaseType() {
        return null;
    }

    /**
     * 解析单条 SQL 或多语句脚本（支持 ; 分隔、跨语句临时视图与 USE db 切换）
     *
     * @param sql SQL 语句或脚本
     * @return 每条语句（或每路插入分支）对应的血缘结果列表
     */
    default List<SqlLineageResult> parse(final String sql) {
        return parse(sql, null);
    }

    /**
     * 解析单条 SQL 或多语句脚本（带环境上下文）
     *
     * @param sql         SQL 语句或脚本
     * @param environment 环境上下文（默认库、元数据提供者等）
     * @return 每条语句（或每路插入分支）对应的血缘结果列表
     */
    List<SqlLineageResult> parse(final String sql, final Environment environment);
}
