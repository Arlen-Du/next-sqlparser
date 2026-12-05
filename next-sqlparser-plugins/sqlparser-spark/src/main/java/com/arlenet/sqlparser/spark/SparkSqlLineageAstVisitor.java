package com.arlenet.sqlparser.spark;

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
 * Spark SQL AST 血缘分析访问器
 */
public class SparkSqlLineageAstVisitor extends SqlBaseParserBaseVisitor<Void> {
    private final LineageContext context;
    private final CharStream inputCharStream;
    private Scope currentScope;
    private Scope rootScope;

    public SparkSqlLineageAstVisitor(LineageContext context, CharStream inputCharStream) {
        this.context = context;
        this.inputCharStream = inputCharStream;
        this.currentScope = new Scope(null, context.getSessionViews());
        this.rootScope = this.currentScope;
    }

    public Scope getRootScope() {
        return rootScope;
    }

    @Override
    public Void visitSingleStatement(SqlBaseParser.SingleStatementContext ctx) {
        if (ctx.statement() != null) {
            visit(ctx.statement());
        }
        return null;
    }

    @Override
    public Void visitStatementDefault(SqlBaseParser.StatementDefaultContext ctx) {
        this.rootScope = analyzeQuery(ctx.query(), currentScope);
        return null;
    }

    @Override
    public Void visitDmlStatement(SqlBaseParser.DmlStatementContext ctx) {
        if (ctx.ctes() != null) {
            registerCtes(ctx.ctes(), currentScope);
        }
        if (ctx.dmlStatementNoWith() != null) {
            visit(ctx.dmlStatementNoWith());
        }
        return null;
    }

    @Override
    public Void visitSingleInsertQuery(SqlBaseParser.SingleInsertQueryContext ctx) {
        handleInsertInto(ctx.insertInto());
        this.rootScope = analyzeQuery(ctx.query(), currentScope);
        return null;
    }

    @Override
    public Void visitUse(SqlBaseParser.UseContext ctx) {
        List<String> parts = extractMultipartIdentifier(ctx.multipartIdentifier());
        if (parts.size() >= 2) {
            context.setSwitchedCatalog(parts.get(parts.size() - 2));
            context.setSwitchedDatabase(parts.get(parts.size() - 1));
        } else if (parts.size() == 1) {
            context.setSwitchedDatabase(parts.get(0));
        }
        return null;
    }

    @Override
    public Void visitUseNamespace(SqlBaseParser.UseNamespaceContext ctx) {
        List<String> parts = extractMultipartIdentifier(ctx.multipartIdentifier());
        if (!parts.isEmpty()) {
            context.setSwitchedDatabase(parts.get(parts.size() - 1));
        }
        return null;
    }

    @Override
    public Void visitMultiInsertQuery(SqlBaseParser.MultiInsertQueryContext ctx) {
        Scope fromScope = new Scope(currentScope);
        this.currentScope = fromScope;
        if (ctx.fromClause() != null) {
            processFromClause(ctx.fromClause(), fromScope);
        }
        Set<TableInfo> baseTables = new LinkedHashSet<>(context.getPhysicalTables());
        List<com.arlenet.sqlparser.data.ConditionColumn> baseConds = new ArrayList<>(context.getConditionColumns());

        for (SqlBaseParser.MultiInsertQueryBodyContext body : ctx.multiInsertQueryBody()) {
            List<String> tgtCols = new ArrayList<>();
            TableInfo tgtTable = extractInsertTarget(body.insertInto(), tgtCols);

            Scope bodyScope = new Scope(fromScope);
            for (RelationSource rel : fromScope.getRelations()) {
                bodyScope.addRelation(rel.getAlias(), rel);
            }
            int condStart = context.getConditionColumns().size();
            processFromStatementBody(body.fromStatementBody(), bodyScope);

            Set<TableInfo> branchTables = new LinkedHashSet<>(baseTables);
            if (tgtTable != null) {
                branchTables.add(tgtTable);
            }
            List<com.arlenet.sqlparser.data.ConditionColumn> branchConds = new ArrayList<>(baseConds);
            if (context.getConditionColumns().size() > condStart) {
                branchConds.addAll(context.getConditionColumns().subList(condStart, context.getConditionColumns().size()));
            }

            context.addMultiTargetResult(context.buildSingleResult(
                    OperatorType.INSERT, tgtTable, tgtCols, branchTables, branchConds, bodyScope));
            this.rootScope = bodyScope;
        }
        return null;
    }

    @Override
    public Void visitCreateTable(SqlBaseParser.CreateTableContext ctx) {
        List<String> parts = extractMultipartIdentifier(ctx.createTableHeader().multipartIdentifier());
        OperatorType opType = ctx.query() != null ? OperatorType.CREATE_TABLE_AS_SELECT : OperatorType.INSERT;
        registerTableFromParts(parts, null, opType);
        if (ctx.colTypeList() != null) {
            for (SqlBaseParser.ColTypeContext colType : ctx.colTypeList().colType()) {
                context.getInsertTargetColumns().add(cleanIdentifier(colType.colName.getText()));
            }
        }
        if (ctx.query() != null) {
            this.rootScope = analyzeQuery(ctx.query(), currentScope);
        }
        return null;
    }

    @Override
    public Void visitReplaceTable(SqlBaseParser.ReplaceTableContext ctx) {
        List<String> parts = extractMultipartIdentifier(ctx.replaceTableHeader().multipartIdentifier());
        OperatorType opType = ctx.query() != null ? OperatorType.CREATE_TABLE_AS_SELECT : OperatorType.INSERT;
        registerTableFromParts(parts, null, opType);
        if (ctx.query() != null) {
            this.rootScope = analyzeQuery(ctx.query(), currentScope);
        }
        return null;
    }

    @Override
    public Void visitCreateView(SqlBaseParser.CreateViewContext ctx) {
        List<String> parts = extractMultipartIdentifier(ctx.multipartIdentifier());
        TableInfo viewTable = registerTableFromParts(parts, null, OperatorType.CREATE_VIEW);
        if (ctx.identifierCommentList() != null) {
            for (SqlBaseParser.IdentifierCommentContext ic : ctx.identifierCommentList().identifierComment()) {
                context.getInsertTargetColumns().add(cleanIdentifier(ic.identifier().getText()));
            }
        }
        if (ctx.query() != null) {
            this.rootScope = analyzeQuery(ctx.query(), currentScope);
            context.registerSessionView(viewTable, this.rootScope);
        }
        return null;
    }

    @Override
    public Void visitDeleteFromTable(SqlBaseParser.DeleteFromTableContext ctx) {
        List<String> parts = extractMultipartIdentifier(ctx.multipartIdentifier());
        String alias = extractTableAlias(ctx.tableAlias());
        TableInfo tableInfo = registerTableFromParts(parts, alias, OperatorType.DELETE);
        Scope deleteScope = new Scope(currentScope);
        deleteScope.addRelation(alias != null ? alias : tableInfo.getTable(),
                new RelationSource.PhysicalTableSource(tableInfo, alias));
        if (ctx.whereClause() != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(ctx.whereClause().booleanExpression(), deleteScope);
            context.addCondition(ConditionType.WHERE, getOriginalText(ctx.whereClause().booleanExpression()), cols);
        }
        this.rootScope = deleteScope;
        return null;
    }

    @Override
    public Void visitUpdateTable(SqlBaseParser.UpdateTableContext ctx) {
        List<String> parts = extractMultipartIdentifier(ctx.multipartIdentifier());
        String alias = extractTableAlias(ctx.tableAlias());
        TableInfo tableInfo = registerTableFromParts(parts, alias, OperatorType.UPDATE);
        Scope updateScope = new Scope(currentScope);
        updateScope.addRelation(alias != null ? alias : tableInfo.getTable(),
                new RelationSource.PhysicalTableSource(tableInfo, alias));
        if (ctx.setClause() != null && ctx.setClause().assignmentList() != null) {
            for (SqlBaseParser.AssignmentContext assign : ctx.setClause().assignmentList().assignment()) {
                List<String> keyParts = extractMultipartIdentifier(assign.key);
                String targetCol = keyParts.get(keyParts.size() - 1);
                Set<ColumnInfo> srcCols = extractColumnsFromExpression(assign.value, updateScope);
                updateScope.addOutputColumn(OutputColumn.builder()
                        .name(targetCol)
                        .expression(getOriginalText(assign.value))
                        .sourceColumns(srcCols)
                        .build());
            }
        }
        if (ctx.whereClause() != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(ctx.whereClause().booleanExpression(), updateScope);
            context.addCondition(ConditionType.WHERE, getOriginalText(ctx.whereClause().booleanExpression()), cols);
        }
        this.rootScope = updateScope;
        return null;
    }

    @Override
    public Void visitMergeIntoTable(SqlBaseParser.MergeIntoTableContext ctx) {
        List<String> targetParts = extractMultipartIdentifier(ctx.target);
        String targetAlias = extractTableAlias(ctx.targetAlias);
        TableInfo targetTableInfo = registerTableFromParts(targetParts, targetAlias, OperatorType.MERGE);

        Scope mergeScope = new Scope(currentScope);
        mergeScope.addRelation(targetAlias != null ? targetAlias : targetTableInfo.getTable(),
                new RelationSource.PhysicalTableSource(targetTableInfo, targetAlias));

        if (ctx.source != null) {
            List<String> srcParts = extractMultipartIdentifier(ctx.source);
            String srcAlias = extractTableAlias(ctx.sourceAlias);
            RelationSource rel = resolveMultipartOrPhysicalRelation(srcParts, srcAlias, Collections.emptyList(), mergeScope);
            mergeScope.addRelation(srcAlias != null ? srcAlias : rel.getAlias(), rel);
        } else if (ctx.sourceQuery != null) {
            String srcAlias = extractTableAlias(ctx.sourceAlias);
            Scope subScope = analyzeQuery(ctx.sourceQuery, mergeScope);
            mergeScope.addRelation(srcAlias, new RelationSource.SubquerySource(subScope, srcAlias));
        }

        if (ctx.mergeCondition != null) {
            Set<ColumnInfo> onCols = extractColumnsFromExpression(ctx.mergeCondition, mergeScope);
            context.addCondition(ConditionType.JOIN_ON, getOriginalText(ctx.mergeCondition), onCols);
        }

        for (SqlBaseParser.MatchedClauseContext matched : ctx.matchedClause()) {
            if (matched.matchedCond != null) {
                Set<ColumnInfo> cols = extractColumnsFromExpression(matched.matchedCond, mergeScope);
                context.addCondition(ConditionType.WHERE, getOriginalText(matched.matchedCond), cols);
            }
            if (matched.matchedAction() != null && matched.matchedAction().assignmentList() != null) {
                for (SqlBaseParser.AssignmentContext assign : matched.matchedAction().assignmentList().assignment()) {
                    List<String> keyParts = extractMultipartIdentifier(assign.key);
                    String colName = keyParts.get(keyParts.size() - 1);
                    Set<ColumnInfo> srcCols = extractColumnsFromExpression(assign.value, mergeScope);
                    mergeOrAddOutputColumn(mergeScope, colName, getOriginalText(assign.value), srcCols);
                }
            }
        }

        for (SqlBaseParser.NotMatchedClauseContext notMatched : ctx.notMatchedClause()) {
            if (notMatched.notMatchedCond != null) {
                Set<ColumnInfo> cols = extractColumnsFromExpression(notMatched.notMatchedCond, mergeScope);
                context.addCondition(ConditionType.WHERE, getOriginalText(notMatched.notMatchedCond), cols);
            }
            if (notMatched.notMatchedAction() != null && notMatched.notMatchedAction().columns != null) {
                List<SqlBaseParser.MultipartIdentifierContext> cols = notMatched.notMatchedAction().columns.multipartIdentifier();
                List<SqlBaseParser.ExpressionContext> exprs = notMatched.notMatchedAction().expression();
                for (int i = 0; i < cols.size() && i < exprs.size(); i++) {
                    List<String> keyParts = extractMultipartIdentifier(cols.get(i));
                    String colName = keyParts.get(keyParts.size() - 1);
                    Set<ColumnInfo> srcCols = extractColumnsFromExpression(exprs.get(i), mergeScope);
                    mergeOrAddOutputColumn(mergeScope, colName, getOriginalText(exprs.get(i)), srcCols);
                }
            }
        }

        this.rootScope = mergeScope;
        return null;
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

    private void handleInsertInto(SqlBaseParser.InsertIntoContext ctx) {
        if (ctx instanceof SqlBaseParser.InsertOverwriteTableContext) {
            SqlBaseParser.InsertOverwriteTableContext iot = (SqlBaseParser.InsertOverwriteTableContext) ctx;
            List<String> parts = extractMultipartIdentifier(iot.multipartIdentifier());
            registerTableFromParts(parts, null, OperatorType.INSERT);
            if (iot.identifierList() != null) {
                context.getInsertTargetColumns().addAll(extractIdentifierList(iot.identifierList()));
            }
        } else if (ctx instanceof SqlBaseParser.InsertIntoTableContext) {
            SqlBaseParser.InsertIntoTableContext iit = (SqlBaseParser.InsertIntoTableContext) ctx;
            List<String> parts = extractMultipartIdentifier(iit.multipartIdentifier());
            registerTableFromParts(parts, null, OperatorType.INSERT);
            if (iit.identifierList() != null) {
                context.getInsertTargetColumns().addAll(extractIdentifierList(iit.identifierList()));
            }
        }
    }

    private TableInfo extractInsertTarget(SqlBaseParser.InsertIntoContext ctx, List<String> targetColsOut) {
        if (ctx instanceof SqlBaseParser.InsertOverwriteTableContext) {
            SqlBaseParser.InsertOverwriteTableContext iot = (SqlBaseParser.InsertOverwriteTableContext) ctx;
            if (iot.identifierList() != null) {
                targetColsOut.addAll(extractIdentifierList(iot.identifierList()));
            }
            return registerTableFromParts(extractMultipartIdentifier(iot.multipartIdentifier()), null, OperatorType.INSERT);
        } else if (ctx instanceof SqlBaseParser.InsertIntoTableContext) {
            SqlBaseParser.InsertIntoTableContext iit = (SqlBaseParser.InsertIntoTableContext) ctx;
            if (iit.identifierList() != null) {
                targetColsOut.addAll(extractIdentifierList(iit.identifierList()));
            }
            return registerTableFromParts(extractMultipartIdentifier(iit.multipartIdentifier()), null, OperatorType.INSERT);
        }
        return null;
    }

    private Scope analyzeQuery(SqlBaseParser.QueryContext ctx, Scope parentScope) {
        Scope queryScope = new Scope(parentScope);
        if (ctx.ctes() != null) {
            registerCtes(ctx.ctes(), queryScope);
        }
        Scope termScope = analyzeQueryTerm(ctx.queryTerm(), queryScope);
        if (ctx.queryOrganization() != null) {
            termScope.setAllowOutputAlias(true);
            processQueryOrganization(ctx.queryOrganization(), termScope);
        }
        return termScope;
    }

    private void registerCtes(SqlBaseParser.CtesContext ctes, Scope targetScope) {
        for (SqlBaseParser.NamedQueryContext namedQuery : ctes.namedQuery()) {
            String cteName = cleanIdentifier(namedQuery.name.getText());
            Scope cteScope = analyzeQuery(namedQuery.query(), targetScope);
            if (namedQuery.columnAliases != null) {
                List<String> aliases = extractIdentifierList(namedQuery.columnAliases);
                List<OutputColumn> outputs = cteScope.getOutputColumns();
                for (int i = 0; i < aliases.size() && i < outputs.size(); i++) {
                    outputs.get(i).setName(aliases.get(i));
                }
            }
            targetScope.registerCte(cteName, cteScope);
        }
    }

    private Scope analyzeQueryTerm(SqlBaseParser.QueryTermContext ctx, Scope parentScope) {
        if (ctx instanceof SqlBaseParser.QueryTermDefaultContext) {
            return analyzeQueryPrimary(((SqlBaseParser.QueryTermDefaultContext) ctx).queryPrimary(), parentScope);
        } else if (ctx instanceof SqlBaseParser.SetOperationContext) {
            SqlBaseParser.SetOperationContext setOp = (SqlBaseParser.SetOperationContext) ctx;
            Scope left = analyzeQueryTerm(setOp.left, parentScope);
            Scope right = analyzeQueryTerm(setOp.right, parentScope);
            return Scope.mergeSetOperation(left, right, parentScope);
        }
        return new Scope(parentScope);
    }

    private Scope analyzeQueryPrimary(SqlBaseParser.QueryPrimaryContext ctx, Scope parentScope) {
        if (ctx instanceof SqlBaseParser.QueryPrimaryDefaultContext) {
            SqlBaseParser.QuerySpecificationContext spec = ((SqlBaseParser.QueryPrimaryDefaultContext) ctx).querySpecification();
            return analyzeQuerySpecification(spec, parentScope);
        } else if (ctx instanceof SqlBaseParser.SubqueryContext) {
            return analyzeQuery(((SqlBaseParser.SubqueryContext) ctx).query(), parentScope);
        } else if (ctx instanceof SqlBaseParser.TableContext) {
            Scope tableScope = new Scope(parentScope);
            List<String> parts = extractMultipartIdentifier(((SqlBaseParser.TableContext) ctx).multipartIdentifier());
            RelationSource rel = resolveMultipartOrPhysicalRelation(parts, null, Collections.emptyList(), tableScope);
            tableScope.addRelation(rel.getAlias(), rel);
            for (OutputColumn col : tableScope.expandStar(null, context.getMetadataProvider())) {
                tableScope.addOutputColumn(col);
            }
            return tableScope;
        } else if (ctx instanceof SqlBaseParser.FromStmtContext) {
            SqlBaseParser.FromStatementContext fromStmt = ((SqlBaseParser.FromStmtContext) ctx).fromStatement();
            Scope fromScope = new Scope(parentScope);
            processFromClause(fromStmt.fromClause(), fromScope);
            for (SqlBaseParser.FromStatementBodyContext body : fromStmt.fromStatementBody()) {
                processFromStatementBody(body, fromScope);
            }
            return fromScope;
        }
        return new Scope(parentScope);
    }

    private Scope analyzeQuerySpecification(SqlBaseParser.QuerySpecificationContext ctx, Scope parentScope) {
        Scope specScope = new Scope(parentScope);
        if (ctx instanceof SqlBaseParser.RegularQuerySpecificationContext) {
            SqlBaseParser.RegularQuerySpecificationContext reg = (SqlBaseParser.RegularQuerySpecificationContext) ctx;
            // 1. 先解析 FROM / JOIN 子句构建数据源符号表
            if (reg.fromClause() != null) {
                processFromClause(reg.fromClause(), specScope);
            }
            // 2. 解析查询块级 LATERAL VIEW
            if (reg.lateralView() != null) {
                for (SqlBaseParser.LateralViewContext lv : reg.lateralView()) {
                    processLateralView(lv, specScope);
                }
            }
            // 3. 解析 SELECT 投影列
            if (reg.selectClause() != null) {
                processSelectClause(reg.selectClause(), specScope);
            }
            // 4. 解析 WHERE 过滤条件
            if (reg.whereClause() != null) {
                Set<ColumnInfo> cols = extractColumnsFromExpression(reg.whereClause().booleanExpression(), specScope);
                context.addCondition(ConditionType.WHERE, getOriginalText(reg.whereClause().booleanExpression()), cols);
            }
            specScope.setAllowOutputAlias(true);
            // 5. 解析 GROUP BY 聚合条件
            if (reg.aggregationClause() != null) {
                processAggregationClause(reg.aggregationClause(), specScope);
            }
            // 6. 解析 HAVING 过滤条件
            if (reg.havingClause() != null) {
                Set<ColumnInfo> cols = extractColumnsFromExpression(reg.havingClause().booleanExpression(), specScope);
                context.addCondition(ConditionType.HAVING, getOriginalText(reg.havingClause().booleanExpression()), cols);
            }
        }
        return specScope;
    }

    private void processFromStatementBody(SqlBaseParser.FromStatementBodyContext body, Scope scope) {
        if (body.lateralView() != null) {
            for (SqlBaseParser.LateralViewContext lv : body.lateralView()) {
                processLateralView(lv, scope);
            }
        }
        if (body.selectClause() != null) {
            processSelectClause(body.selectClause(), scope);
        }
        if (body.whereClause() != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(body.whereClause().booleanExpression(), scope);
            context.addCondition(ConditionType.WHERE, getOriginalText(body.whereClause().booleanExpression()), cols);
        }
        scope.setAllowOutputAlias(true);
        if (body.aggregationClause() != null) {
            processAggregationClause(body.aggregationClause(), scope);
        }
        if (body.havingClause() != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(body.havingClause().booleanExpression(), scope);
            context.addCondition(ConditionType.HAVING, getOriginalText(body.havingClause().booleanExpression()), cols);
        }
        if (body.queryOrganization() != null) {
            processQueryOrganization(body.queryOrganization(), scope);
        }
    }

    private void processFromClause(SqlBaseParser.FromClauseContext fromClause, Scope scope) {
        for (SqlBaseParser.RelationContext rel : fromClause.relation()) {
            processRelation(rel, scope);
        }
        if (fromClause.lateralView() != null) {
            for (SqlBaseParser.LateralViewContext lv : fromClause.lateralView()) {
                processLateralView(lv, scope);
            }
        }
    }

    private void processRelation(SqlBaseParser.RelationContext relCtx, Scope scope) {
        int beforeLeft = scope.getRelations().size();
        processRelationPrimary(relCtx.relationPrimary(), scope);
        if (relCtx.joinRelation() != null) {
            for (SqlBaseParser.JoinRelationContext joinCtx : relCtx.joinRelation()) {
                processRelationPrimary(joinCtx.right, scope);
                int afterRight = scope.getRelations().size();
                if (joinCtx.joinCriteria() != null) {
                    if (joinCtx.joinCriteria().booleanExpression() != null) {
                        Set<ColumnInfo> cols = extractColumnsFromExpression(joinCtx.joinCriteria().booleanExpression(), scope);
                        context.addCondition(ConditionType.JOIN_ON, getOriginalText(joinCtx.joinCriteria().booleanExpression()), cols);
                    } else if (joinCtx.joinCriteria().identifierList() != null) {
                        List<String> usingCols = extractIdentifierList(joinCtx.joinCriteria().identifierList());
                        List<RelationSource> joinParticipants = scope.getRelations().subList(beforeLeft, afterRight);
                        Set<ColumnInfo> allResolved = new LinkedHashSet<>();
                        for (String uCol : usingCols) {
                            Set<ColumnInfo> colResolved = new LinkedHashSet<>();
                            for (RelationSource r : joinParticipants) {
                                colResolved.addAll(r.resolveColumn(uCol));
                            }
                            scope.registerUsingColumn(uCol, colResolved);
                            allResolved.addAll(colResolved);
                        }
                        context.addCondition(ConditionType.JOIN_ON, getOriginalText(joinCtx.joinCriteria()), allResolved);
                    }
                }
            }
        }
    }

    private void processRelationPrimary(SqlBaseParser.RelationPrimaryContext primary, Scope scope) {
        if (primary instanceof SqlBaseParser.TableNameContext) {
            SqlBaseParser.TableNameContext tnc = (SqlBaseParser.TableNameContext) primary;
            List<String> parts = extractMultipartIdentifier(tnc.multipartIdentifier());
            String alias = extractTableAlias(tnc.tableAlias());
            List<String> colAliases = extractTableColumnAliases(tnc.tableAlias());
            RelationSource source = resolveMultipartOrPhysicalRelation(parts, alias, colAliases, scope);
            scope.addRelation(alias != null ? alias : source.getAlias(), source);
        } else if (primary instanceof SqlBaseParser.AliasedQueryContext) {
            SqlBaseParser.AliasedQueryContext aqc = (SqlBaseParser.AliasedQueryContext) primary;
            String alias = extractTableAlias(aqc.tableAlias());
            List<String> colAliases = extractTableColumnAliases(aqc.tableAlias());
            Scope subScope = analyzeQuery(aqc.query(), scope);
            scope.addRelation(alias, new RelationSource.SubquerySource(subScope, alias, colAliases));
        } else if (primary instanceof SqlBaseParser.AliasedRelationContext) {
            SqlBaseParser.AliasedRelationContext arc = (SqlBaseParser.AliasedRelationContext) primary;
            processRelation(arc.relation(), scope);
        } else if (primary instanceof SqlBaseParser.TableValuedFunctionContext) {
            SqlBaseParser.FunctionTableContext ft = ((SqlBaseParser.TableValuedFunctionContext) primary).functionTable();
            String alias = extractTableAlias(ft.tableAlias());
            List<String> colAliases = extractTableColumnAliases(ft.tableAlias());
            if (colAliases.isEmpty()) {
                colAliases = Collections.singletonList("col");
            }
            Set<ColumnInfo> inputCols = new LinkedHashSet<>();
            if (ft.expression() != null) {
                for (SqlBaseParser.ExpressionContext expr : ft.expression()) {
                    inputCols.addAll(extractColumnsFromExpression(expr, scope));
                }
            }
            scope.addRelation(alias, new RelationSource.LateralViewSource(alias, colAliases, inputCols));
        } else if (primary instanceof SqlBaseParser.InlineTableDefault2Context) {
            SqlBaseParser.InlineTableContext inline = ((SqlBaseParser.InlineTableDefault2Context) primary).inlineTable();
            String alias = extractTableAlias(inline.tableAlias());
            List<String> colAliases = extractTableColumnAliases(inline.tableAlias());
            Scope inlineScope = new Scope(scope);
            if (!colAliases.isEmpty()) {
                for (String colAlias : colAliases) {
                    inlineScope.addOutputColumn(OutputColumn.builder()
                            .name(colAlias)
                            .expression(colAlias)
                            .build());
                }
            }
            scope.addRelation(alias, new RelationSource.SubquerySource(inlineScope, alias, colAliases));
        }
    }

    private RelationSource resolveMultipartOrPhysicalRelation(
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
        return new RelationSource.PhysicalTableSource(tableInfo, alias, colAliases);
    }

    private void processLateralView(SqlBaseParser.LateralViewContext lv, Scope scope) {
        Set<ColumnInfo> inputCols = new LinkedHashSet<>();
        if (lv.expression() != null) {
            for (SqlBaseParser.ExpressionContext expr : lv.expression()) {
                inputCols.addAll(extractColumnsFromExpression(expr, scope));
            }
        }
        String tblAlias = lv.tblName != null ? cleanIdentifier(lv.tblName.getText()) : null;
        List<String> colAliases = new ArrayList<>();
        if (lv.colName != null) {
            for (SqlBaseParser.IdentifierContext id : lv.colName) {
                colAliases.add(cleanIdentifier(id.getText()));
            }
        }
        if (colAliases.isEmpty()) {
            colAliases.add("col");
        }
        scope.addRelation(tblAlias, new RelationSource.LateralViewSource(tblAlias, colAliases, inputCols));
    }

    private void processSelectClause(SqlBaseParser.SelectClauseContext selectCtx, Scope scope) {
        if (selectCtx.namedExpressionSeq() == null) {
            return;
        }
        for (SqlBaseParser.NamedExpressionContext namedExpr : selectCtx.namedExpressionSeq().namedExpression()) {
            SqlBaseParser.ExpressionContext expr = namedExpr.expression();
            SqlBaseParser.PrimaryExpressionContext primary = unwrapPrimaryExpression(expr);

            if (primary instanceof SqlBaseParser.StarContext) {
                SqlBaseParser.StarContext star = (SqlBaseParser.StarContext) primary;
                String qualifier = null;
                if (star.qualifiedName() != null) {
                    List<SqlBaseParser.IdentifierContext> ids = star.qualifiedName().identifier();
                    qualifier = cleanIdentifier(ids.get(ids.size() - 1).getText());
                }
                List<OutputColumn> expanded = scope.expandStar(qualifier, context.getMetadataProvider());
                for (OutputColumn col : expanded) {
                    scope.addOutputColumn(col);
                }
                continue;
            }

            Set<ColumnInfo> srcCols = extractColumnsFromExpression(expr, scope);
            String exprText = getOriginalText(expr);

            if (namedExpr.identifierList() != null) {
                List<String> multiNames = extractIdentifierList(namedExpr.identifierList());
                for (String colName : multiNames) {
                    scope.addOutputColumn(OutputColumn.builder()
                            .name(colName)
                            .expression(exprText)
                            .sourceColumns(new LinkedHashSet<>(srcCols))
                            .build());
                }
            } else {
                String alias = namedExpr.name != null
                        ? cleanIdentifier(namedExpr.name.getText())
                        : inferExpressionName(primary, exprText);
                scope.addOutputColumn(OutputColumn.builder()
                        .name(alias)
                        .expression(exprText)
                        .sourceColumns(srcCols)
                        .build());
            }
        }
    }

    private void processAggregationClause(SqlBaseParser.AggregationClauseContext aggCtx, Scope scope) {
        Set<ColumnInfo> cols = new LinkedHashSet<>();
        if (aggCtx.groupingExpressions != null) {
            for (SqlBaseParser.ExpressionContext expr : aggCtx.groupingExpressions) {
                String text = getOriginalText(expr).trim();
                if (text.matches("\\d+")) {
                    cols.addAll(scope.resolveOrdinal(Integer.parseInt(text)));
                } else {
                    cols.addAll(extractColumnsFromExpression(expr, scope));
                }
            }
        }
        if (aggCtx.groupingExpressionsWithGroupingAnalytics != null) {
            for (SqlBaseParser.GroupByClauseContext gbc : aggCtx.groupingExpressionsWithGroupingAnalytics) {
                cols.addAll(extractColumnsFromExpression(gbc, scope));
            }
        }
        context.addCondition(ConditionType.GROUP_BY, getOriginalText(aggCtx), cols);
    }

    private void processQueryOrganization(SqlBaseParser.QueryOrganizationContext orgCtx, Scope scope) {
        if (orgCtx.order != null && !orgCtx.order.isEmpty()) {
            Set<ColumnInfo> cols = new LinkedHashSet<>();
            for (SqlBaseParser.SortItemContext sortItem : orgCtx.order) {
                String text = getOriginalText(sortItem.expression()).trim();
                if (text.matches("\\d+")) {
                    cols.addAll(scope.resolveOrdinal(Integer.parseInt(text)));
                } else {
                    cols.addAll(extractColumnsFromExpression(sortItem.expression(), scope));
                }
            }
            String exprText = orgCtx.order.stream().map(this::getOriginalText).collect(Collectors.joining(", "));
            context.addCondition(ConditionType.ORDER_BY, exprText, cols);
        }
    }

    private SqlBaseParser.PrimaryExpressionContext unwrapPrimaryExpression(SqlBaseParser.ExpressionContext expr) {
        if (expr == null || !(expr.booleanExpression() instanceof SqlBaseParser.PredicatedContext)) {
            return null;
        }
        SqlBaseParser.PredicatedContext pred = (SqlBaseParser.PredicatedContext) expr.booleanExpression();
        if (pred.predicate() != null) {
            return null;
        }
        if (pred.valueExpression() instanceof SqlBaseParser.ValueExpressionDefaultContext) {
            return ((SqlBaseParser.ValueExpressionDefaultContext) pred.valueExpression()).primaryExpression();
        }
        return null;
    }

    private String inferExpressionName(SqlBaseParser.PrimaryExpressionContext primary, String fallback) {
        if (primary instanceof SqlBaseParser.ColumnReferenceContext) {
            return cleanIdentifier(((SqlBaseParser.ColumnReferenceContext) primary).identifier().getText());
        } else if (primary instanceof SqlBaseParser.DereferenceContext) {
            return cleanIdentifier(((SqlBaseParser.DereferenceContext) primary).fieldName.getText());
        }
        return fallback;
    }

    /**
     * 从任意表达式子树中提取所有引用的物理表字段（支持嵌套函数、CASE WHEN、标量子查询、EXISTS/IN 子查询）
     */
    private Set<ColumnInfo> extractColumnsFromExpression(ParserRuleContext exprCtx, Scope scope) {
        if (exprCtx == null) {
            return Collections.emptySet();
        }
        Set<ColumnInfo> result = new LinkedHashSet<>();
        Set<String> lambdaVars = new LinkedHashSet<>();

        new SqlBaseParserBaseVisitor<Void>() {
            @Override
            public Void visitLambda(SqlBaseParser.LambdaContext ctx) {
                List<String> added = new ArrayList<>();
                for (SqlBaseParser.IdentifierContext id : ctx.identifier()) {
                    String name = cleanIdentifier(id.getText()).toLowerCase();
                    lambdaVars.add(name);
                    added.add(name);
                }
                if (ctx.expression() != null) {
                    visit(ctx.expression());
                }
                lambdaVars.removeAll(added);
                return null;
            }

            @Override
            public Void visitDereference(SqlBaseParser.DereferenceContext ctx) {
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
                        // struct 字段访问 (如 col.sub_field)，first 是列名
                        result.addAll(scope.resolveColumn(null, first, context.getMetadataProvider()));
                    }
                    return null;
                }
                return super.visitDereference(ctx);
            }

            @Override
            public Void visitColumnReference(SqlBaseParser.ColumnReferenceContext ctx) {
                String colName = cleanIdentifier(ctx.identifier().getText());
                if (!lambdaVars.contains(colName.toLowerCase())) {
                    result.addAll(scope.resolveColumn(null, colName, context.getMetadataProvider()));
                }
                return null;
            }

            @Override
            public Void visitStar(SqlBaseParser.StarContext ctx) {
                String qualifier = null;
                if (ctx.qualifiedName() != null) {
                    List<SqlBaseParser.IdentifierContext> ids = ctx.qualifiedName().identifier();
                    qualifier = cleanIdentifier(ids.get(ids.size() - 1).getText());
                }
                for (OutputColumn out : scope.expandStar(qualifier, context.getMetadataProvider())) {
                    result.addAll(out.getSourceColumns());
                }
                return null;
            }

            @Override
            public Void visitSubqueryExpression(SqlBaseParser.SubqueryExpressionContext ctx) {
                Scope subScope = analyzeQuery(ctx.query(), scope);
                for (OutputColumn out : subScope.getOutputColumns()) {
                    result.addAll(out.getSourceColumns());
                }
                return null;
            }

            @Override
            public Void visitExists(SqlBaseParser.ExistsContext ctx) {
                int condStart = context.getConditionColumns().size();
                Scope subScope = analyzeQuery(ctx.query(), scope);
                for (OutputColumn out : subScope.getOutputColumns()) {
                    result.addAll(out.getSourceColumns());
                }
                for (int i = condStart; i < context.getConditionColumns().size(); i++) {
                    result.addAll(context.getConditionColumns().get(i).getColumns());
                }
                return null;
            }

            @Override
            public Void visitPredicate(SqlBaseParser.PredicateContext ctx) {
                if (ctx.query() != null) {
                    Scope subScope = analyzeQuery(ctx.query(), scope);
                    for (OutputColumn out : subScope.getOutputColumns()) {
                        result.addAll(out.getSourceColumns());
                    }
                }
                if (ctx.lower != null) {
                    visit(ctx.lower);
                }
                if (ctx.upper != null) {
                    visit(ctx.upper);
                }
                if (ctx.pattern != null) {
                    visit(ctx.pattern);
                }
                if (ctx.right != null) {
                    visit(ctx.right);
                }
                if (ctx.expression() != null) {
                    for (SqlBaseParser.ExpressionContext e : ctx.expression()) {
                        visit(e);
                    }
                }
                return null;
            }
        }.visit(exprCtx);

        return result;
    }

    private List<String> extractDereferenceChain(SqlBaseParser.PrimaryExpressionContext ctx) {
        if (ctx instanceof SqlBaseParser.DereferenceContext) {
            SqlBaseParser.DereferenceContext deref = (SqlBaseParser.DereferenceContext) ctx;
            List<String> baseChain = extractDereferenceChain(deref.base);
            if (!baseChain.isEmpty()) {
                baseChain.add(cleanIdentifier(deref.fieldName.getText()));
                return baseChain;
            }
            return Collections.emptyList();
        } else if (ctx instanceof SqlBaseParser.ColumnReferenceContext) {
            List<String> list = new ArrayList<>();
            list.add(cleanIdentifier(((SqlBaseParser.ColumnReferenceContext) ctx).identifier().getText()));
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

    private List<String> extractMultipartIdentifier(SqlBaseParser.MultipartIdentifierContext ctx) {
        if (ctx == null || ctx.parts == null) {
            return Collections.emptyList();
        }
        List<String> list = new ArrayList<>(ctx.parts.size());
        for (SqlBaseParser.ErrorCapturingIdentifierContext part : ctx.parts) {
            list.add(cleanIdentifier(part.getText()));
        }
        return list;
    }

    private List<String> extractIdentifierList(SqlBaseParser.IdentifierListContext ctx) {
        if (ctx == null || ctx.identifierSeq() == null) {
            return Collections.emptyList();
        }
        List<String> list = new ArrayList<>();
        for (SqlBaseParser.ErrorCapturingIdentifierContext id : ctx.identifierSeq().ident) {
            list.add(cleanIdentifier(id.getText()));
        }
        return list;
    }

    private String extractTableAlias(SqlBaseParser.TableAliasContext ctx) {
        if (ctx == null || ctx.strictIdentifier() == null) {
            return null;
        }
        return cleanIdentifier(ctx.strictIdentifier().getText());
    }

    private List<String> extractTableColumnAliases(SqlBaseParser.TableAliasContext ctx) {
        if (ctx == null || ctx.identifierList() == null) {
            return Collections.emptyList();
        }
        return extractIdentifierList(ctx.identifierList());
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
