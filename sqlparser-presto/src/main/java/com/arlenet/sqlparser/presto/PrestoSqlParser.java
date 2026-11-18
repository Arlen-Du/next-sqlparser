package com.arlenet.sqlparser.presto;

import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.data.SqlLineageResult;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.enums.DatabaseType;
import com.arlenet.sqlparser.exception.SqlParseException;
import com.arlenet.sqlparser.lineage.LineageContext;
import com.arlenet.sqlparser.lineage.Scope;
import com.arlenet.sqlparser.util.SqlSplitter;
import com.facebook.presto.sql.parser.ParsingException;
import com.facebook.presto.sql.parser.ParsingOptions;
import com.facebook.presto.sql.parser.SqlParser;
import com.facebook.presto.sql.tree.Statement;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
        LineageContext context = parseSingleStatement(sql, environment, new LinkedHashMap<>());
        return context.buildResult(context.getSessionViews().get("__last__"));
    }

    @Override
    public List<SqlLineageResult> parseLineages(String sqlScript, Environment environment) {
        List<String> statements = SqlSplitter.split(sqlScript);
        List<SqlLineageResult> results = new ArrayList<>(statements.size());
        Map<String, Scope> sessionViews = new LinkedHashMap<>();

        Environment sessionEnv = Environment.builder()
                .databaseType(DatabaseType.Presto)
                .defaultCatalog(environment != null ? environment.getDefaultCatalog() : null)
                .defaultDatabase(environment != null ? environment.getDefaultDatabase() : null)
                .metadataProvider(environment != null ? environment.getMetadataProvider() : null)
                .build();

        for (String stmt : statements) {
            LineageContext ctx = parseSingleStatement(stmt, sessionEnv, sessionViews);
            if (ctx.getSwitchedCatalog() != null) {
                sessionEnv.setDefaultCatalog(ctx.getSwitchedCatalog());
            }
            if (ctx.getSwitchedDatabase() != null) {
                sessionEnv.setDefaultDatabase(ctx.getSwitchedDatabase());
            }
            Scope lastScope = sessionViews.remove("__last__");
            results.add(ctx.buildResult(lastScope));
        }
        return results;
    }

    private LineageContext parseSingleStatement(String sql, Environment environment, Map<String, Scope> sessionViews) {
        if (sql == null || sql.trim().isEmpty()) {
            throw new SqlParseException("SQL must not be null or empty");
        }
        String cleanedSql = stripTrailingSemicolon(sql);
        Statement statement;
        try {
            statement = PRESTO_PARSER.createStatement(cleanedSql, PARSING_OPTIONS);
        } catch (ParsingException e) {
            throw new SqlParseException(e.getErrorMessage(), e.getLineNumber(), e.getColumnNumber(), sql, e);
        }

        LineageContext context = new LineageContext(environment, sessionViews);
        PrestoSqlLineageAstVisitor visitor = new PrestoSqlLineageAstVisitor(context);
        visitor.analyze(statement);
        sessionViews.put("__last__", visitor.getRootScope());
        return context;
    }

    private String stripTrailingSemicolon(String sql) {
        String s = sql.trim();
        while (s.endsWith(";")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        return s;
    }
}
