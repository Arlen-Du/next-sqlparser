package com.arlenet.sqlparser.presto;

import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.data.SqlLineageResult;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.enums.DatabaseType;
import com.arlenet.sqlparser.lineage.LineageContext;
import com.facebook.presto.sql.parser.ParsingOptions;
import com.facebook.presto.sql.parser.SqlParser;
import com.facebook.presto.sql.tree.Statement;

import java.util.List;

/**
 * Presto SQL 血缘解析器实现（基于官方轻量级 presto-parser）
 */
public class PrestoSqlParser implements NextSqlParser {
    private static final SqlParser PRESTO_PARSER = new SqlParser();
    private static final ParsingOptions PARSING_OPTIONS = new ParsingOptions(
            ParsingOptions.DecimalLiteralTreatment.AS_DECIMAL);

    @Override
    public DatabaseType getDatabaseType() {
        return DatabaseType.Presto;
    }

    @Override
    public List<TableInfo> parseTableList(String sql) {
        return parseLineage(sql, null).getTables();
    }

    @Override
    public SqlLineageResult parseLineage(String sql, Environment environment) {
        if (sql == null || sql.trim().isEmpty()) {
            throw new IllegalArgumentException("SQL must not be null or empty");
        }
        String cleanedSql = stripTrailingSemicolon(sql);
        Statement statement = PRESTO_PARSER.createStatement(cleanedSql, PARSING_OPTIONS);
        LineageContext context = new LineageContext(environment);
        PrestoSqlLineageAstVisitor visitor = new PrestoSqlLineageAstVisitor(context);
        visitor.analyze(statement);
        return context.buildResult(visitor.getRootScope());
    }

    private String stripTrailingSemicolon(String sql) {
        String s = sql.trim();
        while (s.endsWith(";")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        return s;
    }
}
