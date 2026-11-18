package com.arlenet.sqlparser.spark;

import com.arlenet.sqlparser.api.NextSqlParser;
import com.arlenet.sqlparser.constants.Environment;
import com.arlenet.sqlparser.data.SqlLineageResult;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.enums.DatabaseType;
import com.arlenet.sqlparser.lineage.LineageContext;
import org.antlr.v4.runtime.BailErrorStrategy;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.misc.ParseCancellationException;

import java.util.List;

/**
 * Spark SQL 血缘解析器实现（基于 ANTLR4 Spark 官方语法）
 */
public class SparkSqlParser implements NextSqlParser {

    @Override
    public DatabaseType getDatabaseType() {
        return DatabaseType.Spark;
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
        CharStream rawStream = CharStreams.fromString(sql);
        UpperCaseCharStream upperStream = new UpperCaseCharStream(rawStream);
        SqlBaseLexer lexer = new SqlBaseLexer(upperStream);
        CommonTokenStream tokenStream = new CommonTokenStream(lexer);
        SqlBaseParser parser = new SqlBaseParser(tokenStream);

        // 先尝试 SLL 快速模式，失败则回退到 LL 标准模式
        SqlBaseParser.SingleStatementContext tree;
        try {
            parser.getInterpreter().setPredictionMode(PredictionMode.SLL);
            parser.setErrorHandler(new BailErrorStrategy());
            tree = parser.singleStatement();
        } catch (ParseCancellationException e) {
            tokenStream.seek(0);
            parser.reset();
            parser.getInterpreter().setPredictionMode(PredictionMode.LL);
            parser.setErrorHandler(new DefaultErrorStrategy());
            tree = parser.singleStatement();
        }

        LineageContext context = new LineageContext(environment);
        SparkSqlLineageAstVisitor visitor = new SparkSqlLineageAstVisitor(context, rawStream);
        visitor.visit(tree);
        return context.buildResult(visitor.getRootScope());
    }
}
