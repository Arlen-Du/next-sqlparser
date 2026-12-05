package com.arlenet.sqlparser.starrocks;

import com.arlenet.sqlparser.data.ColumnInfo;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.enums.ConditionType;
import com.arlenet.sqlparser.enums.OperatorType;
import com.arlenet.sqlparser.lineage.LineageContext;
import com.arlenet.sqlparser.lineage.OutputColumn;
import com.arlenet.sqlparser.lineage.RelationSource;
import com.arlenet.sqlparser.lineage.Scope;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.misc.Interval;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * StarRocks SQL AST 血缘分析访问器（基于 StarRocks 官方 ANTLR4 语法）
 */
public class StarRocksSqlLineageAstVisitor extends StarRocksBaseVisitor<Void> {
    private final LineageContext context;
    private final CharStream inputCharStream;
    private Scope currentScope;
    private Scope rootScope;

    public StarRocksSqlLineageAstVisitor(LineageContext context, CharStream inputCharStream) {
        this.context = context;
        this.inputCharStream = inputCharStream;
        this.currentScope = new Scope(null, context.getSessionViews());
        this.rootScope = this.currentScope;
    }

    public Scope getRootScope() {
        return rootScope;
    }

    @Override
    public Void visitSingleStatement(StarRocksParser.SingleStatementContext ctx) {
        if (ctx.statement() != null) {
            visit(ctx.statement());
        }
        return null;
    }

    @Override
    public Void visitUseDatabaseStatement(StarRocksParser.UseDatabaseStatementContext ctx) {
        List<String> parts = extractQualifiedName(ctx.qualifiedName());
        if (parts.size() >= 2) {
            context.setSwitchedCatalog(parts.get(parts.size() - 2));
            context.setSwitchedDatabase(parts.get(parts.size() - 1));
        } else if (parts.size() == 1) {
            context.setSwitchedDatabase(parts.get(0));
        }
        return null;
    }

    @Override
    public Void visitQueryStatement(StarRocksParser.QueryStatementContext ctx) {
        if (ctx.queryRelation() != null) {
            this.rootScope = analyzeQueryRelation(ctx.queryRelation(), currentScope);
        }
        return null;
    }

    @Override
    public Void visitInsertStatement(StarRocksParser.InsertStatementContext ctx) {
        if (ctx.qualifiedName() != null) {
            List<String> parts = extractQualifiedName(ctx.qualifiedName());
            registerTableFromParts(parts, null, OperatorType.INSERT);
        }
        if (ctx.insertLabelOrColumnAliases() != null) {
            for (StarRocksParser.InsertLabelOrColumnAliasesContext ilca : ctx.insertLabelOrColumnAliases()) {
                if (ilca.columnAliasesOrByName() != null && ilca.columnAliasesOrByName().columnAliases() != null) {
                    context.getInsertTargetColumns().addAll(
                            extractColumnAliases(ilca.columnAliasesOrByName().columnAliases()));
                }
            }
        }
        if (ctx.queryStatement() != null && ctx.queryStatement().queryRelation() != null) {
            this.rootScope = analyzeQueryRelation(ctx.queryStatement().queryRelation(), currentScope);
        }
        return null;
    }

    @Override
    public Void visitCreateTableAsSelectStatement(StarRocksParser.CreateTableAsSelectStatementContext ctx) {
        List<String> parts = extractQualifiedName(ctx.qualifiedName());
        registerTableFromParts(parts, null, OperatorType.CREATE_TABLE_AS_SELECT);
        if (ctx.identifier() != null) {
            for (StarRocksParser.IdentifierContext id : ctx.identifier()) {
                context.getInsertTargetColumns().add(cleanIdentifier(id.getText()));
            }
        }
        if (ctx.queryStatement() != null && ctx.queryStatement().queryRelation() != null) {
            this.rootScope = analyzeQueryRelation(ctx.queryStatement().queryRelation(), currentScope);
        }
        return null;
    }

    @Override
    public Void visitCreateViewStatement(StarRocksParser.CreateViewStatementContext ctx) {
        List<String> parts = extractQualifiedName(ctx.qualifiedName());
        TableInfo viewTable = registerTableFromParts(parts, null, OperatorType.CREATE_VIEW);
        if (ctx.columnNameWithComment() != null) {
            for (StarRocksParser.ColumnNameWithCommentContext col : ctx.columnNameWithComment()) {
                context.getInsertTargetColumns().add(cleanIdentifier(col.columnName.getText()));
            }
        }
        if (ctx.queryStatement() != null && ctx.queryStatement().queryRelation() != null) {
            this.rootScope = analyzeQueryRelation(ctx.queryStatement().queryRelation(), currentScope);
            context.registerSessionView(viewTable, this.rootScope);
        }
        return null;
    }

    @Override
    public Void visitCreateMaterializedViewStatement(StarRocksParser.CreateMaterializedViewStatementContext ctx) {
        List<String> parts = extractQualifiedName(ctx.mvName);
        TableInfo viewTable = registerTableFromParts(parts, null, OperatorType.CREATE_VIEW);
        if (ctx.columnNameWithComment() != null) {
            for (StarRocksParser.ColumnNameWithCommentContext col : ctx.columnNameWithComment()) {
                context.getInsertTargetColumns().add(cleanIdentifier(col.columnName.getText()));
            }
        }
        if (ctx.queryStatement() != null && ctx.queryStatement().queryRelation() != null) {
            this.rootScope = analyzeQueryRelation(ctx.queryStatement().queryRelation(), currentScope);
            context.registerSessionView(viewTable, this.rootScope);
        }
        return null;
    }

    @Override
    public Void visitDeleteStatement(StarRocksParser.DeleteStatementContext ctx) {
        Scope deleteScope = new Scope(currentScope);
        if (ctx.withClause() != null) {
            registerCtes(ctx.withClause(), deleteScope);
        }
        List<String> parts = extractQualifiedName(ctx.qualifiedName());
        TableInfo tableInfo = registerTableFromParts(parts, null, OperatorType.DELETE);
        deleteScope.addRelation(tableInfo.getTable(), new RelationSource.PhysicalTableSource(tableInfo, null));
        if (ctx.using != null) {
            processRelations(ctx.using, deleteScope);
        }
        if (ctx.where != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(ctx.where, deleteScope);
            context.addCondition(ConditionType.WHERE, getOriginalText(ctx.where), cols);
        }
        this.rootScope = deleteScope;
        return null;
    }

    @Override
    public Void visitUpdateStatement(StarRocksParser.UpdateStatementContext ctx) {
        Scope updateScope = new Scope(currentScope);
        if (ctx.withClause() != null) {
            registerCtes(ctx.withClause(), updateScope);
        }
        List<String> parts = extractQualifiedName(ctx.qualifiedName());
        TableInfo tableInfo = registerTableFromParts(parts, null, OperatorType.UPDATE);
        updateScope.addRelation(tableInfo.getTable(), new RelationSource.PhysicalTableSource(tableInfo, null));
        if (ctx.fromClause() != null) {
            processFromClause(ctx.fromClause(), updateScope);
        }
        if (ctx.assignmentList() != null) {
            for (StarRocksParser.AssignmentContext assign : ctx.assignmentList().assignment()) {
                String colName = cleanIdentifier(assign.identifier().getText());
                Set<ColumnInfo> srcCols = extractColumnsFromExpression(assign.expressionOrDefault(), updateScope);
                updateScope.addOutputColumn(OutputColumn.builder()
                        .name(colName)
                        .expression(getOriginalText(assign.expressionOrDefault()))
                        .sourceColumns(srcCols)
                        .build());
            }
        }
        if (ctx.where != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(ctx.where, updateScope);
            context.addCondition(ConditionType.WHERE, getOriginalText(ctx.where), cols);
        }
        this.rootScope = updateScope;
        return null;
    }

    private Scope analyzeQueryRelation(StarRocksParser.QueryRelationContext ctx, Scope parentScope) {
        Scope queryScope = new Scope(parentScope);
        if (ctx.withClause() != null) {
            registerCtes(ctx.withClause(), queryScope);
        }
        if (ctx.queryNoWith() != null) {
            return analyzeQueryNoWith(ctx.queryNoWith(), queryScope);
        }
        return queryScope;
    }

    private void registerCtes(StarRocksParser.WithClauseContext withClause, Scope targetScope) {
        for (StarRocksParser.CommonTableExpressionContext cte : withClause.commonTableExpression()) {
            String cteName = cleanIdentifier(cte.name.getText());
            Scope cteScope = analyzeQueryRelation(cte.queryRelation(), targetScope);
            if (cte.columnAliases() != null) {
                List<String> aliases = extractColumnAliases(cte.columnAliases());
                List<OutputColumn> outputs = cteScope.getOutputColumns();
                for (int i = 0; i < aliases.size() && i < outputs.size(); i++) {
                    outputs.get(i).setName(aliases.get(i));
                }
            }
            targetScope.registerCte(cteName, cteScope);
        }
    }

    private Scope analyzeQueryNoWith(StarRocksParser.QueryNoWithContext ctx, Scope parentScope) {
        Scope primaryScope = analyzeQueryPrimary(ctx.queryPrimary(), parentScope);
        if (ctx.sortItem() != null && !ctx.sortItem().isEmpty()) {
            primaryScope.setAllowOutputAlias(true);
            Set<ColumnInfo> orderCols = new LinkedHashSet<>();
            List<String> exprTexts = new ArrayList<>();
            for (StarRocksParser.SortItemContext item : ctx.sortItem()) {
                if (item.expression() != null) {
                    String text = getOriginalText(item.expression()).trim();
                    if (text.matches("\\d+")) {
                        orderCols.addAll(primaryScope.resolveOrdinal(Integer.parseInt(text)));
                    } else {
                        orderCols.addAll(extractColumnsFromExpression(item.expression(), primaryScope));
                    }
                    exprTexts.add(text);
                }
            }
            context.addCondition(ConditionType.ORDER_BY, String.join(", ", exprTexts), orderCols);
        }
        return primaryScope;
    }

    private Scope analyzeQueryPrimary(StarRocksParser.QueryPrimaryContext ctx, Scope parentScope) {
        if (ctx instanceof StarRocksParser.QueryPrimaryDefaultContext) {
            return analyzeQuerySpecification(
                    ((StarRocksParser.QueryPrimaryDefaultContext) ctx).querySpecification(), parentScope);
        } else if (ctx instanceof StarRocksParser.QueryWithParenthesesContext) {
            StarRocksParser.SubqueryContext sub = ((StarRocksParser.QueryWithParenthesesContext) ctx).subquery();
            return analyzeQueryRelation(sub.queryRelation(), parentScope);
        } else if (ctx instanceof StarRocksParser.SetOperationContext) {
            StarRocksParser.SetOperationContext setOp = (StarRocksParser.SetOperationContext) ctx;
            Scope left = analyzeQueryPrimary(setOp.left, parentScope);
            Scope right = analyzeQueryPrimary(setOp.right, parentScope);
            return Scope.mergeSetOperation(left, right, parentScope);
        }
        return new Scope(parentScope);
    }

    private Scope analyzeQuerySpecification(StarRocksParser.QuerySpecificationContext ctx, Scope parentScope) {
        Scope specScope = new Scope(parentScope);
        // 1. FROM / JOIN
        if (ctx.fromClause() != null) {
            processFromClause(ctx.fromClause(), specScope);
        }
        // 2. SELECT 投影列
        if (ctx.selectItem() != null) {
            for (StarRocksParser.SelectItemContext item : ctx.selectItem()) {
                if (item instanceof StarRocksParser.SelectAllContext) {
                    StarRocksParser.SelectAllContext all = (StarRocksParser.SelectAllContext) item;
                    String qualifier = null;
                    if (all.qualifiedName() != null) {
                        List<String> parts = extractQualifiedName(all.qualifiedName());
                        qualifier = parts.get(parts.size() - 1);
                    }
                    Set<String> excluded = new LinkedHashSet<>();
                    if (all.excludeClause() != null && all.excludeClause().identifier() != null) {
                        for (StarRocksParser.IdentifierContext id : all.excludeClause().identifier()) {
                            excluded.add(cleanIdentifier(id.getText()).toLowerCase());
                        }
                    }
                    for (OutputColumn col : specScope.expandStar(qualifier, context.getMetadataProvider())) {
                        if (!excluded.contains(col.getName().toLowerCase())) {
                            specScope.addOutputColumn(col);
                        }
                    }
                } else if (item instanceof StarRocksParser.SelectSingleContext) {
                    StarRocksParser.SelectSingleContext single = (StarRocksParser.SelectSingleContext) item;
                    StarRocksParser.ExpressionContext expr = single.expression();
                    Set<ColumnInfo> srcCols = extractColumnsFromExpression(expr, specScope);
                    String exprText = getOriginalText(expr);
                    String alias = null;
                    if (single.identifier() != null) {
                        alias = cleanIdentifier(single.identifier().getText());
                    } else if (single.string() != null) {
                        alias = cleanString(single.string().getText());
                    } else {
                        alias = inferExpressionName(expr, exprText);
                    }
                    specScope.addOutputColumn(OutputColumn.builder()
                            .name(alias)
                            .expression(exprText)
                            .sourceColumns(srcCols)
                            .build());
                }
            }
        }
        // 3. WHERE
        if (ctx.where != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(ctx.where, specScope);
            context.addCondition(ConditionType.WHERE, getOriginalText(ctx.where), cols);
        }
        specScope.setAllowOutputAlias(true);
        // 4. GROUP BY
        if (ctx.groupingElement() != null) {
            String text = getOriginalText(ctx.groupingElement()).trim();
            Set<ColumnInfo> cols;
            if (text.matches("\\d+")) {
                cols = specScope.resolveOrdinal(Integer.parseInt(text));
            } else {
                cols = extractColumnsFromExpression(ctx.groupingElement(), specScope);
            }
            context.addCondition(ConditionType.GROUP_BY, text, cols);
        }
        // 5. HAVING
        if (ctx.having != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(ctx.having, specScope);
            context.addCondition(ConditionType.HAVING, getOriginalText(ctx.having), cols);
        }
        return specScope;
    }

    private void processFromClause(StarRocksParser.FromClauseContext fromClause, Scope scope) {
        if (fromClause instanceof StarRocksParser.FromContext) {
            StarRocksParser.FromContext fc = (StarRocksParser.FromContext) fromClause;
            if (fc.relations() != null) {
                processRelations(fc.relations(), scope);
            }
        }
    }

    private void processRelations(StarRocksParser.RelationsContext relationsCtx, Scope scope) {
        for (StarRocksParser.RelationContext rel : relationsCtx.relation()) {
            processRelation(rel, scope);
        }
    }

    private void processRelation(StarRocksParser.RelationContext relCtx, Scope scope) {
        int beforeLeft = scope.getRelations().size();
        if (relCtx.relationPrimary() != null) {
            processRelationPrimary(relCtx.relationPrimary(), scope);
        }
        if (relCtx.joinRelation() != null) {
            for (StarRocksParser.JoinRelationContext joinCtx : relCtx.joinRelation()) {
                processRelationPrimary(joinCtx.rightRelation, scope);
                int afterRight = scope.getRelations().size();
                if (joinCtx.joinCriteria() != null) {
                    if (joinCtx.joinCriteria().expression() != null) {
                        Set<ColumnInfo> cols = extractColumnsFromExpression(joinCtx.joinCriteria().expression(), scope);
                        context.addCondition(ConditionType.JOIN_ON, getOriginalText(joinCtx.joinCriteria().expression()), cols);
                    } else if (joinCtx.joinCriteria().identifier() != null && !joinCtx.joinCriteria().identifier().isEmpty()) {
                        List<RelationSource> joinParticipants = scope.getRelations().subList(beforeLeft, afterRight);
                        Set<ColumnInfo> allResolved = new LinkedHashSet<>();
                        for (StarRocksParser.IdentifierContext id : joinCtx.joinCriteria().identifier()) {
                            String col = cleanIdentifier(id.getText());
                            Set<ColumnInfo> colResolved = new LinkedHashSet<>();
                            for (RelationSource r : joinParticipants) {
                                colResolved.addAll(r.resolveColumn(col));
                            }
                            scope.registerUsingColumn(col, colResolved);
                            allResolved.addAll(colResolved);
                        }
                        context.addCondition(ConditionType.JOIN_ON, getOriginalText(joinCtx.joinCriteria()), allResolved);
                    }
                }
            }
        }
    }

    private void processRelationPrimary(StarRocksParser.RelationPrimaryContext primary, Scope scope) {
        if (primary instanceof StarRocksParser.TableAtomContext) {
            StarRocksParser.TableAtomContext tac = (StarRocksParser.TableAtomContext) primary;
            List<String> parts = extractQualifiedName(tac.qualifiedName());
            String alias = tac.alias != null ? cleanIdentifier(tac.alias.getText()) : null;
            RelationSource source = resolveQualifiedOrPhysicalRelation(parts, alias, Collections.emptyList(), scope);
            scope.addRelation(alias != null ? alias : source.getAlias(), source);
        } else if (primary instanceof StarRocksParser.SubqueryWithAliasContext) {
            StarRocksParser.SubqueryWithAliasContext sq = (StarRocksParser.SubqueryWithAliasContext) primary;
            String alias = sq.alias != null ? cleanIdentifier(sq.alias.getText()) : null;
            List<String> colAliases = sq.columnAliases() != null
                    ? extractColumnAliases(sq.columnAliases()) : Collections.emptyList();
            Scope subScope = analyzeQueryRelation(sq.subquery().queryRelation(), scope);
            scope.addRelation(alias, new RelationSource.SubquerySource(subScope, alias, colAliases));
        } else if (primary instanceof StarRocksParser.TableFunctionContext) {
            StarRocksParser.TableFunctionContext tfc = (StarRocksParser.TableFunctionContext) primary;
            String alias = tfc.alias != null ? cleanIdentifier(tfc.alias.getText()) : null;
            List<String> colAliases = tfc.columnAliases() != null
                    ? extractColumnAliases(tfc.columnAliases()) : Collections.singletonList("col");
            Set<ColumnInfo> inputCols = extractColumnsFromExpression(tfc.expressionList(), scope);
            scope.addRelation(alias, new RelationSource.LateralViewSource(alias, colAliases, inputCols));
        } else if (primary instanceof StarRocksParser.InlineTableContext) {
            StarRocksParser.InlineTableContext itc = (StarRocksParser.InlineTableContext) primary;
            String alias = itc.alias != null ? cleanIdentifier(itc.alias.getText()) : null;
            List<String> colAliases = itc.columnAliases() != null
                    ? extractColumnAliases(itc.columnAliases()) : Collections.emptyList();
            Scope inlineScope = new Scope(scope);
            for (String colAlias : colAliases) {
                inlineScope.addOutputColumn(OutputColumn.builder().name(colAlias).expression(colAlias).build());
            }
            scope.addRelation(alias, new RelationSource.SubquerySource(inlineScope, alias, colAliases));
        } else if (primary instanceof StarRocksParser.ParenthesizedRelationContext) {
            processRelations(((StarRocksParser.ParenthesizedRelationContext) primary).relations(), scope);
        }
    }

    private RelationSource resolveQualifiedOrPhysicalRelation(
            List<String> parts, String alias, List<String> colAliases, Scope scope) {
        if (!parts.isEmpty()) {
            String fullName = String.join(".", parts);
            Scope cteScope = scope.findCte(fullName);
            if (cteScope == null && parts.size() == 1) {
                cteScope = scope.findCte(parts.get(0));
            }
            if (cteScope == null) {
                cteScope = context.findSessionView(parts);
            }
            if (cteScope != null) {
                return new RelationSource.SubquerySource(
                        cteScope, alias != null ? alias : parts.get(parts.size() - 1), colAliases);
            }
        }
        TableInfo tableInfo = registerTableFromParts(parts, alias, OperatorType.SELECT);
        return new RelationSource.PhysicalTableSource(tableInfo, alias);
    }

    private String inferExpressionName(StarRocksParser.ExpressionContext expr, String fallback) {
        if (!(expr instanceof StarRocksParser.ExpressionDefaultContext)) {
            return fallback;
        }
        StarRocksParser.ExpressionDefaultContext ed = (StarRocksParser.ExpressionDefaultContext) expr;
        if (ed.BINARY() != null || !(ed.booleanExpression() instanceof StarRocksParser.BooleanExpressionDefaultContext)) {
            return fallback;
        }
        StarRocksParser.PredicateContext pred =
                ((StarRocksParser.BooleanExpressionDefaultContext) ed.booleanExpression()).predicate();
        if (pred == null || pred.predicateOperations() != null
                || !(pred.valueExpression() instanceof StarRocksParser.ValueExpressionDefaultContext)) {
            return fallback;
        }
        StarRocksParser.PrimaryExpressionContext primary =
                ((StarRocksParser.ValueExpressionDefaultContext) pred.valueExpression()).primaryExpression();
        if (primary instanceof StarRocksParser.ColumnRefContext) {
            return cleanIdentifier(((StarRocksParser.ColumnRefContext) primary).columnReference().identifier().getText());
        } else if (primary instanceof StarRocksParser.DereferenceContext) {
            StarRocksParser.DereferenceContext deref = (StarRocksParser.DereferenceContext) primary;
            if (deref.fieldName != null) {
                return cleanIdentifier(deref.fieldName.getText());
            } else if (deref.DOT_IDENTIFIER() != null) {
                String text = deref.DOT_IDENTIFIER().getText();
                return cleanIdentifier(text.startsWith(".") ? text.substring(1) : text);
            }
        }
        return fallback;
    }

    private Set<ColumnInfo> extractColumnsFromExpression(ParserRuleContext exprCtx, Scope scope) {
        if (exprCtx == null) {
            return Collections.emptySet();
        }
        Set<ColumnInfo> result = new LinkedHashSet<>();
        Set<String> lambdaVars = new LinkedHashSet<>();

        new StarRocksBaseVisitor<Void>() {
            @Override
            public Void visitLambdaFunctionExpr(StarRocksParser.LambdaFunctionExprContext ctx) {
                List<String> added = new ArrayList<>();
                if (ctx.identifier() != null) {
                    String name = cleanIdentifier(ctx.identifier().getText()).toLowerCase();
                    lambdaVars.add(name);
                    added.add(name);
                }
                if (ctx.identifierList() != null && ctx.identifierList().identifier() != null) {
                    for (StarRocksParser.IdentifierContext id : ctx.identifierList().identifier()) {
                        String name = cleanIdentifier(id.getText()).toLowerCase();
                        lambdaVars.add(name);
                        added.add(name);
                    }
                }
                if (ctx.expression() != null) {
                    visit(ctx.expression());
                }
                if (ctx.expressionList() != null) {
                    visit(ctx.expressionList());
                }
                lambdaVars.removeAll(added);
                return null;
            }

            @Override
            public Void visitDereference(StarRocksParser.DereferenceContext ctx) {
                List<String> chain = extractDereferenceChain(ctx);
                if (chain.size() >= 2) {
                    int n = chain.size();
                    String lastCol = chain.get(n - 1);
                    String prevPart = chain.get(n - 2);
                    RelationSource rel = scope.findRelation(prevPart);
                    if (rel != null) {
                        result.addAll(scope.resolveColumn(prevPart, lastCol, context.getMetadataProvider()));
                        return null;
                    }
                    String first = chain.get(0);
                    String second = chain.get(1);
                    RelationSource firstRel = scope.findRelation(first);
                    if (firstRel != null) {
                        result.addAll(scope.resolveColumn(first, second, context.getMetadataProvider()));
                    } else {
                        result.addAll(scope.resolveColumn(null, first, context.getMetadataProvider()));
                    }
                    return null;
                }
                return super.visitDereference(ctx);
            }

            @Override
            public Void visitColumnRef(StarRocksParser.ColumnRefContext ctx) {
                String colName = cleanIdentifier(ctx.columnReference().identifier().getText());
                if (!lambdaVars.contains(colName.toLowerCase())) {
                    result.addAll(scope.resolveColumn(null, colName, context.getMetadataProvider()));
                }
                return null;
            }

            @Override
            public Void visitSubqueryExpression(StarRocksParser.SubqueryExpressionContext ctx) {
                Scope subScope = analyzeQueryRelation(ctx.subquery().queryRelation(), scope);
                for (OutputColumn out : subScope.getOutputColumns()) {
                    result.addAll(out.getSourceColumns());
                }
                return null;
            }

            @Override
            public Void visitExists(StarRocksParser.ExistsContext ctx) {
                int condStart = context.getConditionColumns().size();
                Scope subScope = analyzeQueryRelation(ctx.queryRelation(), scope);
                for (OutputColumn out : subScope.getOutputColumns()) {
                    result.addAll(out.getSourceColumns());
                }
                for (int i = condStart; i < context.getConditionColumns().size(); i++) {
                    result.addAll(context.getConditionColumns().get(i).getColumns());
                }
                return null;
            }

            @Override
            public Void visitScalarSubquery(StarRocksParser.ScalarSubqueryContext ctx) {
                if (ctx.booleanExpression() != null) {
                    visit(ctx.booleanExpression());
                }
                Scope subScope = analyzeQueryRelation(ctx.queryRelation(), scope);
                for (OutputColumn out : subScope.getOutputColumns()) {
                    result.addAll(out.getSourceColumns());
                }
                return null;
            }

            @Override
            public Void visitInSubquery(StarRocksParser.InSubqueryContext ctx) {
                Scope subScope = analyzeQueryRelation(ctx.queryRelation(), scope);
                for (OutputColumn out : subScope.getOutputColumns()) {
                    result.addAll(out.getSourceColumns());
                }
                return null;
            }
        }.visit(exprCtx);

        return result;
    }

    private List<String> extractDereferenceChain(StarRocksParser.PrimaryExpressionContext ctx) {
        if (ctx instanceof StarRocksParser.DereferenceContext) {
            StarRocksParser.DereferenceContext deref = (StarRocksParser.DereferenceContext) ctx;
            List<String> baseChain = extractDereferenceChain(deref.base);
            if (!baseChain.isEmpty()) {
                if (deref.fieldName != null) {
                    baseChain.add(cleanIdentifier(deref.fieldName.getText()));
                } else if (deref.DOT_IDENTIFIER() != null) {
                    String text = deref.DOT_IDENTIFIER().getText();
                    baseChain.add(cleanIdentifier(text.startsWith(".") ? text.substring(1) : text));
                }
                return baseChain;
            }
            return Collections.emptyList();
        } else if (ctx instanceof StarRocksParser.ColumnRefContext) {
            List<String> list = new ArrayList<>();
            list.add(cleanIdentifier(((StarRocksParser.ColumnRefContext) ctx).columnReference().identifier().getText()));
            return list;
        }
        return Collections.emptyList();
    }

    private TableInfo registerTableFromParts(List<String> parts, String alias, OperatorType operatorType) {
        String catalog = null;
        String database = null;
        String table;
        if (parts.size() >= 3) {
            catalog = parts.get(parts.size() - 3);
            database = parts.get(parts.size() - 2);
            table = parts.get(parts.size() - 1);
        } else if (parts.size() == 2) {
            database = parts.get(0);
            table = parts.get(1);
        } else {
            table = parts.isEmpty() ? "" : parts.get(0);
        }
        return context.registerPhysicalTable(catalog, database, table, alias, operatorType);
    }

    private List<String> extractQualifiedName(StarRocksParser.QualifiedNameContext ctx) {
        if (ctx == null || ctx.identifier() == null) {
            return Collections.emptyList();
        }
        return ctx.identifier().stream()
                .map(id -> cleanIdentifier(id.getText()))
                .collect(Collectors.toList());
    }

    private List<String> extractColumnAliases(StarRocksParser.ColumnAliasesContext ctx) {
        if (ctx == null || ctx.identifier() == null) {
            return Collections.emptyList();
        }
        return ctx.identifier().stream()
                .map(id -> cleanIdentifier(id.getText()))
                .collect(Collectors.toList());
    }

    private String cleanIdentifier(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("`") && trimmed.endsWith("`")) {
            return trimmed.substring(1, trimmed.length() - 1).replace("``", "`");
        }
        return trimmed;
    }

    private String cleanString(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() >= 2 && ((trimmed.startsWith("'") && trimmed.endsWith("'"))
                || (trimmed.startsWith("\"") && trimmed.endsWith("\"")))) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }

    private String getOriginalText(ParserRuleContext ctx) {
        if (ctx == null || ctx.start == null || ctx.stop == null) {
            return "";
        }
        int start = ctx.start.getStartIndex();
        int stop = ctx.stop.getStopIndex();
        if (start > stop || inputCharStream == null) {
            return ctx.getText();
        }
        return inputCharStream.getText(Interval.of(start, stop));
    }
}
