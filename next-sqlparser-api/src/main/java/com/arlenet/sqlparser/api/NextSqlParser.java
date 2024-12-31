package com.arlenet.sqlparser.api;

import com.arlenet.sqlparser.data.TableInfo;

import java.util.List;

/***
 *
 */
public interface NextSqlParser {

    /***
     * 解析SQL并返回SQL中的表及其操作类型
     * @param sql
     * @return
     */
    List<TableInfo> parseTableList(final String sql);
}
