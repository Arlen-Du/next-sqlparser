package com.arlenet.sqlparser.hive;

import com.arlenet.sqlparser.data.ColumnInfo;
import com.arlenet.sqlparser.data.ConditionColumn;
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
import org.antlr.v4.runtime.tree.ParseTree;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Hive SQL AST 血缘分析访问器（基于 ANTLR4 Hive v3 语法）
 */
public class HiveSqlLineageAstVisitor extends HiveParserBaseVisitor<Void> {
    private final LineageContext context;
    private final CharStream inputCharStream;
    private Scope currentScope;
    private Scope rootScope;

    public HiveSqlLineageAstVisitor(LineageContext context, CharStream inputCharStream) {
        this.context = context;
        this.inputCharStream = inputCharStream;
        this.currentScope = new Scope(null, context.getSessionViews());
        this.rootScope = this.currentScope;
    }

    public Scope getRootScope() {
        return rootScope;
    }

    @Override
    public Void visitStatements(HiveParser.StatementsContext ctx) {
        if (ctx.statement() != null && !ctx.statement().isEmpty()) {
            visit(ctx.statement(0));
        }
        return null;
    }

    @Override
    public Void visitSwitchDatabaseStatement(HiveParser.SwitchDatabaseStatementContext ctx) {
        if (ctx.identifier() != null) {
            context.setSwitchedDatabase(cleanIdentifier(ctx.identifier().getText()));
        }
        return null;
    }

    @Override
    public Void visitQueryStatementExpression(HiveParser.QueryStatementExpressionContext ctx) {
        this.rootScope = analyzeQueryStatementExpression(ctx, currentScope);
        return null;
    }

    @Override
    public Void visitCreateTableStatement(HiveParser.CreateTableStatementContext ctx) {
        List<String> parts = extractTableName(ctx.tableName(0));
        boolean isCtas = ctx.selectStatementWithCTE() != null;
        OperatorType opType = isCtas ? OperatorType.CREATE_TABLE_AS_SELECT : OperatorType.INSERT;
        registerTableFromParts(parts, null, opType);

        if (ctx.tableName().size() > 1 && ctx.KW_LIKE() != null) {
            // CREATE TABLE tgt LIKE src
            List<String> srcParts = extractTableName(ctx.tableName(1));
            registerTableFromParts(srcParts, null, OperatorType.SELECT);
        }

        if (isCtas) {
            this.rootScope = analyzeSelectStatementWithCTE(ctx.selectStatementWithCTE(), currentScope);
        }
        return null;
    }

    @Override
    public Void visitCreateViewStatement(HiveParser.CreateViewStatementContext ctx) {
        List<String> parts = extractTableName(ctx.tableName());
        TableInfo viewTable = registerTableFromParts(parts, null, OperatorType.CREATE_VIEW);
        if (ctx.columnNameCommentList() != null && ctx.columnNameCommentList().columnNameComment() != null) {
            for (HiveParser.ColumnNameCommentContext col : ctx.columnNameCommentList().columnNameComment()) {
                if (col.identifier() != null) {
                    context.getInsertTargetColumns().add(cleanIdentifier(col.identifier().getText()));
                }
            }
        }
        if (ctx.selectStatementWithCTE() != null) {
            this.rootScope = analyzeSelectStatementWithCTE(ctx.selectStatementWithCTE(), currentScope);
            context.registerSessionView(viewTable, this.rootScope);
        }
        return null;
    }

    @Override
    public Void visitCreateMaterializedViewStatement(HiveParser.CreateMaterializedViewStatementContext ctx) {
        List<String> parts = extractTableName(ctx.tableName());
        TableInfo viewTable = registerTableFromParts(parts, null, OperatorType.CREATE_VIEW);
        if (ctx.selectStatementWithCTE() != null) {
            this.rootScope = analyzeSelectStatementWithCTE(ctx.selectStatementWithCTE(), currentScope);
            context.registerSessionView(viewTable, this.rootScope);
        }
        return null;
    }

    @Override
    public Void visitDeleteStatement(HiveParser.DeleteStatementContext ctx) {
        List<String> parts = extractTableName(ctx.tableName());
        TableInfo tableInfo = registerTableFromParts(parts, null, OperatorType.DELETE);
        Scope deleteScope = new Scope(currentScope);
        deleteScope.addRelation(tableInfo.getTable(), new RelationSource.PhysicalTableSource(tableInfo, null));
        if (ctx.whereClause() != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(ctx.whereClause().searchCondition().expression(), deleteScope);
            context.addCondition(ConditionType.WHERE, getOriginalText(ctx.whereClause().searchCondition()), cols);
        }
        this.rootScope = deleteScope;
        return null;
    }

    @Override
    public Void visitUpdateStatement(HiveParser.UpdateStatementContext ctx) {
        List<String> parts = extractTableName(ctx.tableName());
        TableInfo tableInfo = registerTableFromParts(parts, null, OperatorType.UPDATE);
        Scope updateScope = new Scope(currentScope);
        updateScope.addRelation(tableInfo.getTable(), new RelationSource.PhysicalTableSource(tableInfo, null));
        if (ctx.setColumnsClause() != null) {
            for (HiveParser.ColumnAssignmentClauseContext assign : ctx.setColumnsClause().columnAssignmentClause()) {
                String targetCol = cleanIdentifier(assign.tableOrColumn().getText());
                Set<ColumnInfo> srcCols = extractColumnsFromExpression(assign.expression(), updateScope);
                updateScope.addOutputColumn(OutputColumn.builder()
                        .name(targetCol)
                        .expression(getOriginalText(assign.expression()))
                        .sourceColumns(srcCols)
                        .build());
            }
        }
        if (ctx.whereClause() != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(ctx.whereClause().searchCondition().expression(), updateScope);
            context.addCondition(ConditionType.WHERE, getOriginalText(ctx.whereClause().searchCondition()), cols);
        }
        this.rootScope = updateScope;
        return null;
    }

    @Override
    public Void visitMergeStatement(HiveParser.MergeStatementContext ctx) {
        List<String> targetParts = extractTableName(ctx.tableName());
        String targetAlias = ctx.identifier() != null ? cleanIdentifier(ctx.identifier().getText()) : null;
        TableInfo targetTable = registerTableFromParts(targetParts, targetAlias, OperatorType.MERGE);

        Scope mergeScope = new Scope(currentScope);
        mergeScope.addRelation(targetAlias != null ? targetAlias : targetTable.getTable(),
                new RelationSource.PhysicalTableSource(targetTable, targetAlias));

        if (ctx.joinSourcePart() != null) {
            processJoinSourcePart(ctx.joinSourcePart(), mergeScope);
        }

        if (ctx.expression() != null) {
            Set<ColumnInfo> onCols = extractColumnsFromExpression(ctx.expression(), mergeScope);
            context.addCondition(ConditionType.JOIN_ON, getOriginalText(ctx.expression()), onCols);
        }

        if (ctx.whenClauses() != null) {
            for (HiveParser.WhenMatchedAndClauseContext wma : ctx.whenClauses().whenMatchedAndClause()) {
                if (wma.expression() != null) {
                    Set<ColumnInfo> cols = extractColumnsFromExpression(wma.expression(), mergeScope);
                    context.addCondition(ConditionType.WHERE, getOriginalText(wma.expression()), cols);
                }
                handleMergeUpdate(wma.updateOrDelete(), mergeScope);
            }
            for (HiveParser.WhenMatchedThenClauseContext wmt : ctx.whenClauses().whenMatchedThenClause()) {
                handleMergeUpdate(wmt.updateOrDelete(), mergeScope);
            }
            if (ctx.whenClauses().whenNotMatchedClause() != null) {
                HiveParser.WhenNotMatchedClauseContext wnm = ctx.whenClauses().whenNotMatchedClause();
                if (wnm.expression() != null) {
                    Set<ColumnInfo> cols = extractColumnsFromExpression(wnm.expression(), mergeScope);
                    context.addCondition(ConditionType.WHERE, getOriginalText(wnm.expression()), cols);
                }
                if (wnm.valueRowConstructor() != null
                        && wnm.valueRowConstructor().expressionsInParenthesis() != null
                        && wnm.valueRowConstructor().expressionsInParenthesis().expressionsNotInParenthesis() != null) {
                    HiveParser.ExpressionsNotInParenthesisContext exprList =
                            wnm.valueRowConstructor().expressionsInParenthesis().expressionsNotInParenthesis();
                    List<HiveParser.ExpressionContext> exprs = new ArrayList<>();
                    if (exprList.expression() != null) {
                        exprs.add(exprList.expression());
                    }
                    if (exprList.expressionPart() != null && exprList.expressionPart().expression() != null) {
                        exprs.addAll(exprList.expressionPart().expression());
                    }
                    List<String> metaCols = context.getMetadataProvider() != null
                            ? context.getMetadataProvider().getTableColumns(
                                    targetTable.getCatalog(), targetTable.getDatabase(), targetTable.getTable())
                            : Collections.emptyList();
                    for (int i = 0; i < exprs.size(); i++) {
                        String colName = (metaCols != null && i < metaCols.size()) ? metaCols.get(i) : "col_" + i;
                        Set<ColumnInfo> srcCols = extractColumnsFromExpression(exprs.get(i), mergeScope);
                        mergeOrAddOutputColumn(mergeScope, colName, getOriginalText(exprs.get(i)), srcCols);
                    }
                }
            }
        }

        this.rootScope = mergeScope;
        return null;
    }

    private void handleMergeUpdate(HiveParser.UpdateOrDeleteContext uod, Scope mergeScope) {
        if (uod != null && uod.setColumnsClause() != null) {
            for (HiveParser.ColumnAssignmentClauseContext assign : uod.setColumnsClause().columnAssignmentClause()) {
                String colName = cleanIdentifier(assign.tableOrColumn().getText());
                Set<ColumnInfo> srcCols = extractColumnsFromExpression(assign.expression(), mergeScope);
                mergeOrAddOutputColumn(mergeScope, colName, getOriginalText(assign.expression()), srcCols);
            }
        }
    }

    private void mergeOrAddOutputColumn(Scope scope, String colName, String expr, Set<ColumnInfo> srcCols) {
        for (OutputColumn out : scope.getOutputColumns()) {
            if (out.getName().equalsIgnoreCase(colName)) {
                out.getSourceColumns().addAll(srcCols);
                return;
            }
        }
        scope.addOutputColumn(OutputColumn.builder()
                .name(colName)
                .expression(expr)
                .sourceColumns(new LinkedHashSet<>(srcCols))
                .build());
    }

    private Scope analyzeQueryStatementExpression(HiveParser.QueryStatementExpressionContext ctx, Scope parentScope) {
        Scope queryScope = new Scope(parentScope);
        if (ctx.withClause() != null) {
            registerCtes(ctx.withClause(), queryScope);
        }
        HiveParser.QueryStatementExpressionBodyContext bodyCtx = ctx.queryStatementExpressionBody();
        if (bodyCtx.regularBody() != null) {
            return analyzeRegularBody(bodyCtx.regularBody(), queryScope);
        } else if (bodyCtx.fromStatement() != null) {
            return analyzeFromStatement(bodyCtx.fromStatement(), queryScope);
        }
        return queryScope;
    }

    private Scope analyzeSelectStatementWithCTE(HiveParser.SelectStatementWithCTEContext ctx, Scope parentScope) {
        Scope queryScope = new Scope(parentScope);
        if (ctx.withClause() != null) {
            registerCtes(ctx.withClause(), queryScope);
        }
        if (ctx.selectStatement() != null) {
            return analyzeSelectStatement(ctx.selectStatement(), queryScope);
        }
        return queryScope;
    }

    private void registerCtes(HiveParser.WithClauseContext withClause, Scope targetScope) {
        for (HiveParser.CteStatementContext cte : withClause.cteStatement()) {
            String cteName = cleanIdentifier(cte.identifier().getText());
            Scope cteScope = analyzeQueryStatementExpression(cte.queryStatementExpression(), targetScope);
            targetScope.registerCte(cteName, cteScope);
        }
    }

    private Scope analyzeRegularBody(HiveParser.RegularBodyContext ctx, Scope parentScope) {
        if (ctx.insertClause() != null) {
            List<String> targetCols = new ArrayList<>();
            extractInsertTarget(ctx.insertClause(), targetCols);
            context.getInsertTargetColumns().addAll(targetCols);
        }
        if (ctx.selectStatement() != null) {
            return analyzeSelectStatement(ctx.selectStatement(), parentScope);
        }
        return new Scope(parentScope);
    }

    private Scope analyzeFromStatement(HiveParser.FromStatementContext ctx, Scope parentScope) {
        List<HiveParser.SingleFromStatementContext> singles = ctx.singleFromStatement();
        if (singles.isEmpty()) {
            return new Scope(parentScope);
        }
        Scope current = analyzeSingleFromStatement(singles.get(0), parentScope);
        for (int i = 1; i < singles.size(); i++) {
            Scope right = analyzeSingleFromStatement(singles.get(i), parentScope);
            current = Scope.mergeSetOperation(current, right, parentScope);
        }
        return current;
    }

    private Scope analyzeSingleFromStatement(HiveParser.SingleFromStatementContext ctx, Scope parentScope) {
        Scope fromScope = new Scope(parentScope);
        if (ctx.fromClause() != null) {
            processFromClause(ctx.fromClause(), fromScope);
        }
        List<HiveParser.BodyContext> bodies = ctx.body();
        if (bodies.size() == 1) {
            HiveParser.BodyContext body = bodies.get(0);
            if (body.insertClause() != null) {
                List<String> targetCols = new ArrayList<>();
                extractInsertTarget(body.insertClause(), targetCols);
                context.getInsertTargetColumns().addAll(targetCols);
            }
            processBody(body, fromScope);
            return fromScope;
        }

        // 多路插入（FROM src INSERT INTO t1 ... INSERT INTO t2 ...）
        Set<TableInfo> baseTables = new LinkedHashSet<>(context.getPhysicalTables());
        List<ConditionColumn> baseConds = new ArrayList<>(context.getConditionColumns());
        Scope lastBodyScope = fromScope;

        for (HiveParser.BodyContext body : bodies) {
            List<String> tgtCols = new ArrayList<>();
            TableInfo tgtTable = body.insertClause() != null ? extractInsertTarget(body.insertClause(), tgtCols) : null;

            Scope bodyScope = new Scope(fromScope);
            for (RelationSource rel : fromScope.getRelations()) {
                bodyScope.addRelation(rel.getAlias(), rel);
            }
            int condStart = context.getConditionColumns().size();
            processBody(body, bodyScope);

            Set<TableInfo> branchTables = new LinkedHashSet<>(baseTables);
            if (tgtTable != null) {
                branchTables.add(tgtTable);
            }
            List<ConditionColumn> branchConds = new ArrayList<>(baseConds);
            if (context.getConditionColumns().size() > condStart) {
                branchConds.addAll(context.getConditionColumns().subList(condStart, context.getConditionColumns().size()));
            }
            context.addMultiTargetResult(context.buildSingleResult(
                    tgtTable != null ? OperatorType.INSERT : OperatorType.SELECT,
                    tgtTable, tgtCols, branchTables, branchConds, bodyScope));
            lastBodyScope = bodyScope;
        }
        return lastBodyScope;
    }

    private void processBody(HiveParser.BodyContext body, Scope scope) {
        if (body.lateralView() != null) {
            processLateralView(body.lateralView(), scope);
        }
        if (body.selectClause() != null) {
            processSelectClause(body.selectClause(), scope);
        }
        if (body.whereClause() != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(body.whereClause().searchCondition().expression(), scope);
            context.addCondition(ConditionType.WHERE, getOriginalText(body.whereClause().searchCondition()), cols);
        }
        scope.setAllowOutputAlias(true);
        if (body.groupByClause() != null) {
            Set<ColumnInfo> cols = extractGroupByColumns(body.groupByClause(), scope);
            context.addCondition(ConditionType.GROUP_BY, getOriginalText(body.groupByClause()), cols);
        }
        if (body.havingClause() != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(body.havingClause().havingCondition(), scope);
            context.addCondition(ConditionType.HAVING, getOriginalText(body.havingClause().havingCondition()), cols);
        }
        if (body.orderByClause() != null) {
            Set<ColumnInfo> cols = extractOrderByColumns(body.orderByClause(), scope);
            context.addCondition(ConditionType.ORDER_BY, getOriginalText(body.orderByClause()), cols);
        }
    }

    private Scope analyzeSelectStatement(HiveParser.SelectStatementContext ctx, Scope parentScope) {
        Scope current = analyzeAtomSelectStatement(ctx.atomSelectStatement(), parentScope);
        if (ctx.setOpSelectStatement() != null && ctx.setOpSelectStatement().atomSelectStatement() != null) {
            for (HiveParser.AtomSelectStatementContext rightAtom : ctx.setOpSelectStatement().atomSelectStatement()) {
                Scope right = analyzeAtomSelectStatement(rightAtom, parentScope);
                current = Scope.mergeSetOperation(current, right, parentScope);
            }
        }
        if (ctx.orderByClause() != null) {
            current.setAllowOutputAlias(true);
            Set<ColumnInfo> cols = extractOrderByColumns(ctx.orderByClause(), current);
            context.addCondition(ConditionType.ORDER_BY, getOriginalText(ctx.orderByClause()), cols);
        }
        return current;
    }

    private Scope analyzeAtomSelectStatement(HiveParser.AtomSelectStatementContext ctx, Scope parentScope) {
        if (ctx.selectStatement() != null) {
            return analyzeSelectStatement(ctx.selectStatement(), parentScope);
        }
        Scope specScope = new Scope(parentScope);
        // 1. 先解析 FROM / JOIN
        if (ctx.fromClause() != null) {
            processFromClause(ctx.fromClause(), specScope);
        }
        // 2. 解析 SELECT 投影列
        if (ctx.selectClause() != null) {
            processSelectClause(ctx.selectClause(), specScope);
        }
        // 3. WHERE
        if (ctx.whereClause() != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(ctx.whereClause().searchCondition().expression(), specScope);
            context.addCondition(ConditionType.WHERE, getOriginalText(ctx.whereClause().searchCondition()), cols);
        }
        specScope.setAllowOutputAlias(true);
        // 4. GROUP BY
        if (ctx.groupByClause() != null) {
            Set<ColumnInfo> cols = extractGroupByColumns(ctx.groupByClause(), specScope);
            context.addCondition(ConditionType.GROUP_BY, getOriginalText(ctx.groupByClause()), cols);
        }
        // 5. HAVING
        if (ctx.havingClause() != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(ctx.havingClause().havingCondition(), specScope);
            context.addCondition(ConditionType.HAVING, getOriginalText(ctx.havingClause().havingCondition()), cols);
        }
        return specScope;
    }

    private TableInfo extractInsertTarget(HiveParser.InsertClauseContext ctx, List<String> targetColsOut) {
        HiveParser.TableOrPartitionContext top = null;
        if (ctx.destination() != null && ctx.destination().tableOrPartition() != null) {
            top = ctx.destination().tableOrPartition();
        } else if (ctx.tableOrPartition() != null) {
            top = ctx.tableOrPartition();
        }
        if (ctx.columnNameList() != null && ctx.columnNameList().columnName() != null) {
            for (HiveParser.ColumnNameContext cn : ctx.columnNameList().columnName()) {
                targetColsOut.add(cleanIdentifier(cn.getText()));
            }
        }
        if (top != null && top.tableName() != null) {
            List<String> parts = extractTableName(top.tableName());
            return registerTableFromParts(parts, null, OperatorType.INSERT);
        }
        return null;
    }

    private void processFromClause(HiveParser.FromClauseContext fromClause, Scope scope) {
        if (fromClause.fromSource() == null) {
            return;
        }
        if (fromClause.fromSource().joinSource() != null) {
            processJoinSource(fromClause.fromSource().joinSource(), scope);
        } else if (fromClause.fromSource().uniqueJoinSource() != null) {
            for (HiveParser.UniqueJoinSourceContext ujs : fromClause.fromSource().uniqueJoinSource()) {
                HiveParser.UniqueJoinTableSourceContext ujts = ujs.uniqueJoinTableSource();
                List<String> parts = extractTableName(ujts.tableName());
                String alias = ujts.identifier() != null ? cleanIdentifier(ujts.identifier().getText()) : null;
                RelationSource rel = resolveTableOrCteRelation(parts, alias, Collections.emptyList(), scope);
                scope.addRelation(alias != null ? alias : rel.getAlias(), rel);
                if (ujs.uniqueJoinExpr() != null) {
                    Set<ColumnInfo> cols = extractColumnsFromExpression(ujs.uniqueJoinExpr(), scope);
                    context.addCondition(ConditionType.JOIN_ON, getOriginalText(ujs.uniqueJoinExpr()), cols);
                }
            }
        }
    }

    private void processJoinSource(HiveParser.JoinSourceContext joinSource, Scope scope) {
        int beforeLeft = scope.getRelations().size();
        if (joinSource.children == null) {
            return;
        }
        for (ParseTree child : joinSource.children) {
            if (child instanceof HiveParser.AtomjoinSourceContext) {
                processAtomJoinSource((HiveParser.AtomjoinSourceContext) child, scope);
            } else if (child instanceof HiveParser.JoinSourcePartContext) {
                processJoinSourcePart((HiveParser.JoinSourcePartContext) child, scope);
            } else if (child instanceof HiveParser.ExpressionContext) {
                HiveParser.ExpressionContext onExpr = (HiveParser.ExpressionContext) child;
                Set<ColumnInfo> cols = extractColumnsFromExpression(onExpr, scope);
                context.addCondition(ConditionType.JOIN_ON, getOriginalText(onExpr), cols);
            } else if (child instanceof HiveParser.ColumnParenthesesListContext) {
                HiveParser.ColumnParenthesesListContext usingList = (HiveParser.ColumnParenthesesListContext) child;
                int afterRight = scope.getRelations().size();
                List<RelationSource> joinParticipants = scope.getRelations().subList(beforeLeft, afterRight);
                Set<ColumnInfo> allResolved = new LinkedHashSet<>();
                if (usingList.columnNameList() != null && usingList.columnNameList().columnName() != null) {
                    for (HiveParser.ColumnNameContext cn : usingList.columnNameList().columnName()) {
                        String col = cleanIdentifier(cn.getText());
                        Set<ColumnInfo> colResolved = new LinkedHashSet<>();
                        for (RelationSource r : joinParticipants) {
                            colResolved.addAll(r.resolveColumn(col));
                        }
                        scope.registerUsingColumn(col, colResolved);
                        allResolved.addAll(colResolved);
                    }
                }
                context.addCondition(ConditionType.JOIN_ON, getOriginalText(usingList), allResolved);
            }
        }
    }

    private Set<ColumnInfo> extractGroupByColumns(HiveParser.GroupByClauseContext groupByCtx, Scope scope) {
        if (groupByCtx == null || groupByCtx.groupby_expression() == null) {
            return Collections.emptySet();
        }
        HiveParser.Groupby_expressionContext gbe = groupByCtx.groupby_expression();
        List<HiveParser.ExpressionContext> exprs = new ArrayList<>();
        if (gbe.rollupStandard() != null && gbe.rollupStandard().expression() != null) {
            exprs.addAll(gbe.rollupStandard().expression());
        } else if (gbe.rollupOldSyntax() != null && gbe.rollupOldSyntax().expressionsNotInParenthesis() != null) {
            HiveParser.ExpressionsNotInParenthesisContext enp = gbe.rollupOldSyntax().expressionsNotInParenthesis();
            if (enp.expression() != null) {
                exprs.add(enp.expression());
            }
            if (enp.expressionPart() != null && enp.expressionPart().expression() != null) {
                exprs.addAll(enp.expressionPart().expression());
            }
        }
        return extractGroupByOrOrderByColumns(exprs, scope);
    }

    private Set<ColumnInfo> extractGroupByOrOrderByColumns(List<? extends ParserRuleContext> exprs, Scope scope) {
        Set<ColumnInfo> cols = new LinkedHashSet<>();
        if (exprs != null) {
            for (ParserRuleContext expr : exprs) {
                String text = getOriginalText(expr).trim();
                if (text.matches("\\d+")) {
                    cols.addAll(scope.resolveOrdinal(Integer.parseInt(text)));
                } else {
                    cols.addAll(extractColumnsFromExpression(expr, scope));
                }
            }
        }
        return cols;
    }

    private Set<ColumnInfo> extractOrderByColumns(HiveParser.OrderByClauseContext orderByCtx, Scope scope) {
        Set<ColumnInfo> cols = new LinkedHashSet<>();
        if (orderByCtx != null && orderByCtx.columnRefOrder() != null) {
            for (HiveParser.ColumnRefOrderContext item : orderByCtx.columnRefOrder()) {
                if (item.expression() != null) {
                    String text = getOriginalText(item.expression()).trim();
                    if (text.matches("\\d+")) {
                        cols.addAll(scope.resolveOrdinal(Integer.parseInt(text)));
                    } else {
                        cols.addAll(extractColumnsFromExpression(item.expression(), scope));
                    }
                }
            }
        }
        return cols;
    }

    private void processAtomJoinSource(HiveParser.AtomjoinSourceContext atom, Scope scope) {
        if (atom.tableSource() != null) {
            processTableSource(atom.tableSource(), scope);
        } else if (atom.subQuerySource() != null) {
            processSubQuerySource(atom.subQuerySource(), scope);
        } else if (atom.virtualTableSource() != null) {
            processVirtualTableSource(atom.virtualTableSource(), scope);
        } else if (atom.joinSource() != null) {
            processJoinSource(atom.joinSource(), scope);
        }
        if (atom.lateralView() != null) {
            for (HiveParser.LateralViewContext lv : atom.lateralView()) {
                processLateralView(lv, scope);
            }
        }
    }

    private void processJoinSourcePart(HiveParser.JoinSourcePartContext part, Scope scope) {
        if (part.tableSource() != null) {
            processTableSource(part.tableSource(), scope);
        } else if (part.subQuerySource() != null) {
            processSubQuerySource(part.subQuerySource(), scope);
        } else if (part.virtualTableSource() != null) {
            processVirtualTableSource(part.virtualTableSource(), scope);
        }
        if (part.lateralView() != null) {
            for (HiveParser.LateralViewContext lv : part.lateralView()) {
                processLateralView(lv, scope);
            }
        }
    }

    private void processTableSource(HiveParser.TableSourceContext ts, Scope scope) {
        List<String> parts = extractTableName(ts.tableName());
        String alias = ts.identifier() != null ? cleanIdentifier(ts.identifier().getText()) : null;
        RelationSource rel = resolveTableOrCteRelation(parts, alias, Collections.emptyList(), scope);
        scope.addRelation(alias != null ? alias : rel.getAlias(), rel);
    }

    private void processSubQuerySource(HiveParser.SubQuerySourceContext sq, Scope scope) {
        String alias = sq.identifier() != null ? cleanIdentifier(sq.identifier().getText()) : null;
        Scope subScope = analyzeQueryStatementExpression(sq.queryStatementExpression(), scope);
        scope.addRelation(alias, new RelationSource.SubquerySource(subScope, alias));
    }

    private void processVirtualTableSource(HiveParser.VirtualTableSourceContext vts, Scope scope) {
        String alias = vts.tableAlias() != null ? cleanIdentifier(vts.tableAlias().getText()) : null;
        List<String> colAliases = new ArrayList<>();
        if (vts.identifier() != null) {
            for (HiveParser.IdentifierContext id : vts.identifier()) {
                colAliases.add(cleanIdentifier(id.getText()));
            }
        }
        Scope inlineScope = new Scope(scope);
        for (String col : colAliases) {
            inlineScope.addOutputColumn(OutputColumn.builder().name(col).expression(col).build());
        }
        scope.addRelation(alias, new RelationSource.SubquerySource(inlineScope, alias, colAliases));
    }

    private void processLateralView(HiveParser.LateralViewContext lv, Scope scope) {
        Set<ColumnInfo> inputCols = new LinkedHashSet<>();
        if (lv.function_() != null) {
            inputCols.addAll(extractColumnsFromExpression(lv.function_(), scope));
        }
        String tblAlias = lv.tableAlias() != null ? cleanIdentifier(lv.tableAlias().getText()) : null;
        List<String> colAliases = new ArrayList<>();
        if (lv.identifier() != null) {
            for (HiveParser.IdentifierContext id : lv.identifier()) {
                colAliases.add(cleanIdentifier(id.getText()));
            }
        }
        if (colAliases.isEmpty()) {
            colAliases.add("col");
        }
        scope.addRelation(tblAlias, new RelationSource.LateralViewSource(tblAlias, colAliases, inputCols));
    }

    private void processSelectClause(HiveParser.SelectClauseContext selectClause, Scope scope) {
        if (selectClause.selectList() == null || selectClause.selectList().selectItem() == null) {
            return;
        }
        for (HiveParser.SelectItemContext item : selectClause.selectList().selectItem()) {
            if (item.tableAllColumns() != null) {
                HiveParser.TableAllColumnsContext tac = item.tableAllColumns();
                String qualifier = null;
                if (tac.tableName() != null) {
                    List<String> parts = extractTableName(tac.tableName());
                    qualifier = parts.get(parts.size() - 1);
                }
                for (OutputColumn col : scope.expandStar(qualifier, context.getMetadataProvider())) {
                    scope.addOutputColumn(col);
                }
                continue;
            }
            if (item.expression() != null) {
                Set<ColumnInfo> srcCols = extractColumnsFromExpression(item.expression(), scope);
                String exprText = getOriginalText(item.expression());
                List<HiveParser.IdentifierContext> aliases = item.identifier();
                if (aliases != null && aliases.size() > 1) {
                    for (HiveParser.IdentifierContext id : aliases) {
                        scope.addOutputColumn(OutputColumn.builder()
                                .name(cleanIdentifier(id.getText()))
                                .expression(exprText)
                                .sourceColumns(new LinkedHashSet<>(srcCols))
                                .build());
                    }
                } else {
                    String alias = (aliases != null && aliases.size() == 1)
                            ? cleanIdentifier(aliases.get(0).getText())
                            : inferExpressionName(item.expression(), exprText);
                    scope.addOutputColumn(OutputColumn.builder()
                            .name(alias)
                            .expression(exprText)
                            .sourceColumns(srcCols)
                            .build());
                }
            }
        }
    }

    private RelationSource resolveTableOrCteRelation(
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

    private String inferExpressionName(HiveParser.ExpressionContext expr, String fallback) {
        ParserRuleContext cur = expr;
        while (cur != null && !(cur instanceof HiveParser.PrecedenceExpressionContext)) {
            if (cur.getChildCount() == 1 && cur.getChild(0) instanceof ParserRuleContext) {
                cur = (ParserRuleContext) cur.getChild(0);
            } else {
                return fallback;
            }
        }
        if (cur instanceof HiveParser.PrecedenceExpressionContext) {
            HiveParser.PrecedenceExpressionContext prec = (HiveParser.PrecedenceExpressionContext) cur;
            if (prec.atomExpression() != null && prec.atomExpression().tableOrColumn() != null
                    && (prec.expression() == null || prec.expression().isEmpty())) {
                if (prec.identifier() != null && !prec.identifier().isEmpty()) {
                    return cleanIdentifier(prec.identifier(prec.identifier().size() - 1).getText());
                }
                return cleanIdentifier(prec.atomExpression().tableOrColumn().getText());
            }
        }
        return fallback;
    }

    private Set<ColumnInfo> extractColumnsFromExpression(ParserRuleContext exprCtx, Scope scope) {
        if (exprCtx == null) {
            return Collections.emptySet();
        }
        Set<ColumnInfo> result = new LinkedHashSet<>();

        new HiveParserBaseVisitor<Void>() {
            @Override
            public Void visitPrecedenceExpression(HiveParser.PrecedenceExpressionContext ctx) {
                if (ctx.atomExpression() != null && ctx.atomExpression().tableOrColumn() != null) {
                    String first = cleanIdentifier(ctx.atomExpression().tableOrColumn().getText());
                    if (ctx.identifier() != null && !ctx.identifier().isEmpty()) {
                        List<String> chain = new ArrayList<>();
                        chain.add(first);
                        for (HiveParser.IdentifierContext id : ctx.identifier()) {
                            chain.add(cleanIdentifier(id.getText()));
                        }
                        int n = chain.size();
                        String lastCol = chain.get(n - 1);
                        String prevPart = chain.get(n - 2);
                        RelationSource rel = scope.findRelation(prevPart);
                        if (rel != null) {
                            result.addAll(scope.resolveColumn(prevPart, lastCol, context.getMetadataProvider()));
                        } else {
                            RelationSource firstRel = scope.findRelation(first);
                            if (firstRel != null) {
                                result.addAll(scope.resolveColumn(first, chain.get(1), context.getMetadataProvider()));
                            } else {
                                result.addAll(scope.resolveColumn(null, first, context.getMetadataProvider()));
                            }
                        }
                    } else {
                        result.addAll(scope.resolveColumn(null, first, context.getMetadataProvider()));
                    }
                    // 同时提取下标表达式中的字段引用，如 arr[idx]
                    if (ctx.expression() != null) {
                        for (HiveParser.ExpressionContext subExpr : ctx.expression()) {
                            visit(subExpr);
                        }
                    }
                    return null;
                }
                return super.visitPrecedenceExpression(ctx);
            }

            @Override
            public Void visitSubQueryExpression(HiveParser.SubQueryExpressionContext ctx) {
                int condStart = context.getConditionColumns().size();
                Scope subScope = analyzeSelectStatement(ctx.selectStatement(), scope);
                for (OutputColumn out : subScope.getOutputColumns()) {
                    result.addAll(out.getSourceColumns());
                }
                for (int i = condStart; i < context.getConditionColumns().size(); i++) {
                    result.addAll(context.getConditionColumns().get(i).getColumns());
                }
                return null;
            }
        }.visit(exprCtx);

        return result;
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

    private List<String> extractTableName(HiveParser.TableNameContext ctx) {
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
