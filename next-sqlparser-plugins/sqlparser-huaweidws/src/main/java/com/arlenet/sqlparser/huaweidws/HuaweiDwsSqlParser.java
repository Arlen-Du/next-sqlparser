package com.arlenet.sqlparser.huaweidws;

import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.data.SqlLineageResult;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.enums.DatabaseType;
import com.arlenet.sqlparser.exception.SqlParseException;
import com.arlenet.sqlparser.lineage.LineageContext;
import com.arlenet.sqlparser.lineage.Scope;
import com.arlenet.sqlparser.util.SqlSplitter;
import org.antlr.v4.runtime.BailErrorStrategy;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.misc.ParseCancellationException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Huawei DWS (GaussDB(DWS)) SQL 血缘解析器实现（基于 ANTLR4 PostgreSQL/openGauss 语法扩展）
 */
public class HuaweiDwsSqlParser implements NextSqlParser {

    @Override
    public DatabaseType getDatabaseType() {
        return DatabaseType.HuaweiDWS;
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
                .databaseType(DatabaseType.HuaweiDWS)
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
        CharStream rawStream = CharStreams.fromString(sql);
        UpperCaseCharStream upperStream = new UpperCaseCharStream(rawStream);
        HuaweiDwsLexer lexer = new HuaweiDwsLexer(upperStream);
        lexer.removeErrorListeners();
        lexer.addErrorListener(new BaseErrorListener() {
            @Override
            public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol,
                                    int line, int charPositionInLine, String msg, RecognitionException ex) {
                throw new SqlParseException(msg, line, charPositionInLine, sql, ex);
            }
        });
        CommonTokenStream tokenStream = new CommonTokenStream(lexer);
        HuaweiDwsParser parser = new HuaweiDwsParser(tokenStream);
        parser.removeErrorListeners();

        HuaweiDwsParser.SingleStatementContext tree;
        try {
            parser.getInterpreter().setPredictionMode(PredictionMode.SLL);
            parser.setErrorHandler(new BailErrorStrategy());
            tree = parser.singleStatement();
        } catch (ParseCancellationException e) {
            tokenStream.seek(0);
            parser.reset();
            parser.getInterpreter().setPredictionMode(PredictionMode.LL);
            parser.setErrorHandler(new DefaultErrorStrategy());
            parser.addErrorListener(new BaseErrorListener() {
                @Override
                public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol,
                                        int line, int charPositionInLine, String msg, RecognitionException ex) {
                    throw new SqlParseException(msg, line, charPositionInLine, sql, ex);
                }
            });
            tree = parser.singleStatement();
        }

        LineageContext context = new LineageContext(environment, sessionViews);
        HuaweiDwsSqlLineageAstVisitor visitor = new HuaweiDwsSqlLineageAstVisitor(context, rawStream);
        visitor.visit(tree);
        sessionViews.put("__last__", visitor.getRootScope());
        return context;
    }
}
