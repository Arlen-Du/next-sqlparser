package com.arlenet.sqlparser.api;

import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.data.SqlLineageResult;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.enums.DatabaseType;
import com.arlenet.sqlparser.util.SqlSplitter;

import java.util.ArrayList;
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
     * 解析 SQL 并返回 SQL 中的物理表及其操作类型
     *
     * @param sql SQL 语句
     * @return 物理表列表
     */
    List<TableInfo> parseTableList(final String sql);

    /**
     * 解析 SQL 并返回 SQL 中的物理表及其操作类型（带环境上下文）
     *
     * @param sql         SQL 语句
     * @param environment 环境上下文（默认库、元数据提供者等）
     * @return 物理表列表
     */
    default List<TableInfo> parseTableList(final String sql, final Environment environment) {
        return parseLineage(sql, environment).getTables();
    }

    /**
     * 解析单条 SQL 的完整表血缘、字段血缘及关联/过滤字段
     *
     * @param sql SQL 语句
     * @return 完整血缘结果
     */
    default SqlLineageResult parseLineage(final String sql) {
        return parseLineage(sql, null);
    }

    /**
     * 解析单条 SQL 的完整表血缘、字段血缘及关联/过滤字段（带环境上下文）
     *
     * @param sql         SQL 语句
     * @param environment 环境上下文（默认库、元数据提供者等）
     * @return 完整血缘结果
     */
    SqlLineageResult parseLineage(final String sql, final Environment environment);

    /**
     * 解析包含多条 SQL 语句的脚本（支持 ; 分隔、跨语句临时视图与 USE db 切换）
     *
     * @param sqlScript SQL 脚本
     * @return 每条语句对应的血缘结果列表
     */
    default List<SqlLineageResult> parseLineages(final String sqlScript) {
        return parseLineages(sqlScript, null);
    }

    /**
     * 解析包含多条 SQL 语句的脚本（带环境上下文）
     *
     * @param sqlScript   SQL 脚本
     * @param environment 环境上下文
     * @return 每条语句对应的血缘结果列表
     */
    default List<SqlLineageResult> parseLineages(final String sqlScript, final Environment environment) {
        List<String> statements = SqlSplitter.split(sqlScript);
        List<SqlLineageResult> results = new ArrayList<>(statements.size());
        for (String stmt : statements) {
            results.add(parseLineage(stmt, environment));
        }
        return results;
    }
}
