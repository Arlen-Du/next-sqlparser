package com.arlenet.sqlparser.huaweidws;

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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Huawei DWS (GaussDB(DWS)) SQL AST 血缘分析访问器
 */
public class HuaweiDwsSqlLineageAstVisitor extends HuaweiDwsParserBaseVisitor<Void> {
    private final LineageContext context;
    private final CharStream inputCharStream;
    private Scope currentScope;
    private Scope rootScope;
    private Map<String, HuaweiDwsParser.WindowSpecContext> currentNamedWindows = Collections.emptyMap();

    public HuaweiDwsSqlLineageAstVisitor(LineageContext context, CharStream inputCharStream) {
        this.context = context;
        this.inputCharStream = inputCharStream;
        this.currentScope = new Scope(null, context.getSessionViews());
        this.rootScope = this.currentScope;
    }

    public Scope getRootScope() {
        return rootScope;
    }

    @Override
    public Void visitSingleStatement(HuaweiDwsParser.SingleStatementContext ctx) {
        if (ctx.statement() != null) {
            visit(ctx.statement());
        }
        return null;
    }

    @Override
    public Void visitSetCurrentSchemaStatement(HuaweiDwsParser.SetCurrentSchemaStatementContext ctx) {
        if (ctx.qualifiedName() != null) {
            applySwitchedSchemaParts(extractQualifiedName(ctx.qualifiedName()));
        } else if (ctx.STRING_LITERAL() != null) {
            String schema = cleanString(ctx.STRING_LITERAL().getText());
            if (schema != null && !schema.isEmpty()) {
                context.setSwitchedDatabase(schema);
            }
        }
        return null;
    }

    @Override
    public Void visitSetSearchPathStatement(HuaweiDwsParser.SetSearchPathStatementContext ctx) {
        if (ctx.schemaPathItem() != null) {
            for (HuaweiDwsParser.SchemaPathItemContext item : ctx.schemaPathItem()) {
                if (item.qualifiedName() != null) {
                    List<String> parts = extractQualifiedName(item.qualifiedName());
                    if (parts.isEmpty()) {
                        continue;
                    }
                    String last = parts.get(parts.size() - 1);
                    if ("$user".equalsIgnoreCase(last)) {
                        continue;
                    }
                    applySwitchedSchemaParts(parts);
                    break;
                } else if (item.STRING_LITERAL() != null) {
                    String schema = cleanString(item.STRING_LITERAL().getText());
                    if (schema != null && !schema.isEmpty() && !"$user".equalsIgnoreCase(schema)) {
                        context.setSwitchedDatabase(schema);
                        break;
                    }
                }
            }
        }
        return null;
    }

    @Override
    public Void visitUseSchemaStatement(HuaweiDwsParser.UseSchemaStatementContext ctx) {
        applySwitchedSchemaParts(extractQualifiedName(ctx.qualifiedName()));
        return null;
    }

    private void applySwitchedSchemaParts(List<String> parts) {
        if (parts.size() >= 2) {
            context.setSwitchedCatalog(parts.get(parts.size() - 2));
            context.setSwitchedDatabase(parts.get(parts.size() - 1));
        } else if (parts.size() == 1) {
            context.setSwitchedDatabase(parts.get(0));
        }
    }

    @Override
    public Void visitQueryStatement(HuaweiDwsParser.QueryStatementContext ctx) {
        if (ctx.query() != null) {
            this.rootScope = analyzeQuery(ctx.query(), currentScope);
        }
        return null;
    }

    @Override
    public Void visitInsertStatement(HuaweiDwsParser.InsertStatementContext ctx) {
        Scope insertScope = new Scope(currentScope);
        if (ctx.withClause() != null) {
            registerCtes(ctx.withClause(), insertScope);
        }
        TableInfo targetTableInfo = null;
        if (ctx.qualifiedName() != null) {
            List<String> parts = extractQualifiedName(ctx.qualifiedName());
            String alias = ctx.alias != null ? cleanIdentifier(ctx.alias.getText()) : null;
            targetTableInfo = registerTableFromParts(parts, alias, OperatorType.INSERT);
        }
        if (ctx.columnList() != null) {
            context.getInsertTargetColumns().addAll(extractColumnList(ctx.columnList()));
        }
        if (ctx.query() != null) {
            this.rootScope = analyzeQuery(ctx.query(), insertScope);
        } else {
            this.rootScope = insertScope;
        }
        // 处理 ON CONFLICT ... DO UPDATE SET / ON DUPLICATE KEY UPDATE
        if (ctx.onConflictClause() != null || ctx.onDuplicateKeyClause() != null) {
            Scope conflictScope = new Scope(this.rootScope);
            List<String> effectiveTargetCols = !context.getInsertTargetColumns().isEmpty()
                    ? context.getInsertTargetColumns()
                    : Collections.emptyList();
            if (effectiveTargetCols.isEmpty() && targetTableInfo != null && context.getMetadataProvider() != null) {
                List<String> metaCols = context.getMetadataProvider().getTableColumns(
                        targetTableInfo.getCatalog(), targetTableInfo.getDatabase(), targetTableInfo.getTable());
                if (metaCols != null && !metaCols.isEmpty()) {
                    effectiveTargetCols = metaCols;
                }
            }
            if (targetTableInfo != null) {
                String alias = ctx.alias != null ? cleanIdentifier(ctx.alias.getText()) : targetTableInfo.getTable();
                conflictScope.addRelation(alias, new RelationSource.PhysicalTableSource(targetTableInfo, alias));
            }
            if (this.rootScope != null && !this.rootScope.getOutputColumns().isEmpty()) {
                conflictScope.addRelation("excluded",
                        new RelationSource.SubquerySource(this.rootScope, "excluded", effectiveTargetCols));
            }
            if (ctx.onConflictClause() != null) {
                if (ctx.onConflictClause().updateAssignment() != null) {
                    for (HuaweiDwsParser.UpdateAssignmentContext assign : ctx.onConflictClause().updateAssignment()) {
                        processInsertConflictAssignment(assign, conflictScope, effectiveTargetCols);
                    }
                }
                if (ctx.onConflictClause().expression() != null) {
                    Set<ColumnInfo> cols = extractColumnsFromExpression(ctx.onConflictClause().expression(), conflictScope);
                    context.addCondition(ConditionType.WHERE, getOriginalText(ctx.onConflictClause().expression()), cols);
                }
            }
            if (ctx.onDuplicateKeyClause() != null && ctx.onDuplicateKeyClause().updateAssignment() != null) {
                for (HuaweiDwsParser.UpdateAssignmentContext assign : ctx.onDuplicateKeyClause().updateAssignment()) {
                    processInsertConflictAssignment(assign, conflictScope, effectiveTargetCols);
                }
            }
        }
        return null;
    }

    private void processInsertConflictAssignment(
            HuaweiDwsParser.UpdateAssignmentContext assign, Scope conflictScope, List<String> effectiveTargetCols) {
        if (assign instanceof HuaweiDwsParser.SingleUpdateAssignmentContext) {
            HuaweiDwsParser.SingleUpdateAssignmentContext single = (HuaweiDwsParser.SingleUpdateAssignmentContext) assign;
            List<String> keyParts = extractQualifiedName(single.targetCol);
            String colName = keyParts.get(keyParts.size() - 1);
            Set<ColumnInfo> srcCols = extractColumnsFromExpression(single.expressionOrDefault(), conflictScope);
            if (this.rootScope != null) {
                List<OutputColumn> outputs = this.rootScope.getOutputColumns();
                for (int i = 0; i < outputs.size(); i++) {
                    String mappedName = i < effectiveTargetCols.size()
                            ? effectiveTargetCols.get(i)
                            : outputs.get(i).getName();
                    if (mappedName != null && mappedName.equalsIgnoreCase(colName)) {
                        outputs.get(i).getSourceColumns().addAll(srcCols);
                        return;
                    }
                }
            }
        }
    }

    @Override
    public Void visitCreateTableAsStatement(HuaweiDwsParser.CreateTableAsStatementContext ctx) {
        if (ctx.qualifiedName() != null) {
            List<String> parts = extractQualifiedName(ctx.qualifiedName());
            registerTableFromParts(parts, null, OperatorType.CREATE_TABLE_AS_SELECT);
        }
        if (ctx.columnList() != null) {
            context.getInsertTargetColumns().addAll(extractColumnList(ctx.columnList()));
        }
        if (ctx.query() != null) {
            this.rootScope = analyzeQuery(ctx.query(), currentScope);
        }
        return null;
    }

    @Override
    public Void visitCreateViewStatement(HuaweiDwsParser.CreateViewStatementContext ctx) {
        List<String> parts = extractQualifiedName(ctx.qualifiedName());
        TableInfo viewTable = registerTableFromParts(parts, null, OperatorType.CREATE_VIEW);
        if (ctx.columnList() != null) {
            context.getInsertTargetColumns().addAll(extractColumnList(ctx.columnList()));
        }
        if (ctx.query() != null) {
            this.rootScope = analyzeQuery(ctx.query(), currentScope);
            context.registerSessionView(viewTable, this.rootScope);
        }
        return null;
    }

    @Override
    public Void visitCreateMaterializedViewStatement(HuaweiDwsParser.CreateMaterializedViewStatementContext ctx) {
        List<String> parts = extractQualifiedName(ctx.qualifiedName());
        TableInfo viewTable = registerTableFromParts(parts, null, OperatorType.CREATE_VIEW);
        if (ctx.columnList() != null) {
            context.getInsertTargetColumns().addAll(extractColumnList(ctx.columnList()));
        }
        if (ctx.query() != null) {
            this.rootScope = analyzeQuery(ctx.query(), currentScope);
            context.registerSessionView(viewTable, this.rootScope);
        }
        return null;
    }

    @Override
    public Void visitUpdateStatement(HuaweiDwsParser.UpdateStatementContext ctx) {
        Scope updateScope = new Scope(currentScope);
        if (ctx.withClause() != null) {
            registerCtes(ctx.withClause(), updateScope);
        }
        List<String> parts = extractQualifiedName(ctx.qualifiedName());
        String alias = ctx.alias != null ? cleanIdentifier(ctx.alias.getText()) : null;
        TableInfo tableInfo = registerTableFromParts(parts, alias, OperatorType.UPDATE);
        updateScope.addRelation(alias != null ? alias : tableInfo.getTable(),
                new RelationSource.PhysicalTableSource(tableInfo, alias));

        if (ctx.tableReferenceList() != null) {
            processTableReferenceList(ctx.tableReferenceList(), updateScope);
        }
        if (ctx.updateAssignment() != null) {
            for (HuaweiDwsParser.UpdateAssignmentContext assign : ctx.updateAssignment()) {
                processUpdateAssignment(assign, updateScope);
            }
        }
        if (ctx.where != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(ctx.where, updateScope);
            context.addCondition(ConditionType.WHERE, getOriginalText(ctx.where), cols);
        }
        this.rootScope = updateScope;
        return null;
    }

    @Override
    public Void visitDeleteStatement(HuaweiDwsParser.DeleteStatementContext ctx) {
        Scope deleteScope = new Scope(currentScope);
        if (ctx.withClause() != null) {
            registerCtes(ctx.withClause(), deleteScope);
        }
        List<String> parts = extractQualifiedName(ctx.qualifiedName());
        String alias = ctx.alias != null ? cleanIdentifier(ctx.alias.getText()) : null;
        TableInfo tableInfo = registerTableFromParts(parts, alias, OperatorType.DELETE);
        deleteScope.addRelation(alias != null ? alias : tableInfo.getTable(),
                new RelationSource.PhysicalTableSource(tableInfo, alias));

        if (ctx.tableReferenceList() != null) {
            processTableReferenceList(ctx.tableReferenceList(), deleteScope);
        }
        if (ctx.where != null) {
            Set<ColumnInfo> cols = extractColumnsFromExpression(ctx.where, deleteScope);
            context.addCondition(ConditionType.WHERE, getOriginalText(ctx.where), cols);
        }
        this.rootScope = deleteScope;
        return null;
    }

    @Override
    public Void visitMergeStatement(HuaweiDwsParser.MergeStatementContext ctx) {
        Scope mergeScope = new Scope(currentScope);
        if (ctx.withClause() != null) {
            registerCtes(ctx.withClause(), mergeScope);
        }
        List<String> targetParts = extractQualifiedName(ctx.qualifiedName());
        String targetAlias = ctx.targetAlias != null ? cleanIdentifier(ctx.targetAlias.getText()) : null;
        TableInfo targetTableInfo = registerTableFromParts(targetParts, targetAlias, OperatorType.MERGE);
        mergeScope.addRelation(targetAlias != null ? targetAlias : targetTableInfo.getTable(),
                new RelationSource.PhysicalTableSource(targetTableInfo, targetAlias));

        if (ctx.mergeSource() instanceof HuaweiDwsParser.MergeTableSourceContext) {
            HuaweiDwsParser.MergeTableSourceContext src = (HuaweiDwsParser.MergeTableSourceContext) ctx.mergeSource();
            List<String> srcParts = extractQualifiedName(src.qualifiedName());
            String srcAlias = src.sourceAlias != null ? cleanIdentifier(src.sourceAlias.getText()) : null;
            RelationSource rel = resolveQualifiedOrPhysicalRelation(srcParts, srcAlias, Collections.emptyList(), mergeScope);
            mergeScope.addRelation(srcAlias != null ? srcAlias : rel.getAlias(), rel);
        } else if (ctx.mergeSource() instanceof HuaweiDwsParser.MergeSubquerySourceContext) {
            HuaweiDwsParser.MergeSubquerySourceContext src = (HuaweiDwsParser.MergeSubquerySourceContext) ctx.mergeSource();
            String srcAlias = src.sourceAlias != null ? cleanIdentifier(src.sourceAlias.getText()) : null;
            Scope subScope = analyzeQuery(src.query(), mergeScope);
            mergeScope.addRelation(srcAlias, new RelationSource.SubquerySource(subScope, srcAlias));
        }

        if (ctx.mergeCondition != null) {
            Set<ColumnInfo> onCols = extractColumnsFromExpression(ctx.mergeCondition, mergeScope);
            context.addCondition(ConditionType.JOIN_ON, getOriginalText(ctx.mergeCondition), onCols);
        }

        if (ctx.mergeClause() != null) {
            for (HuaweiDwsParser.MergeClauseContext clause : ctx.mergeClause()) {
                if (clause instanceof HuaweiDwsParser.MergeMatchedClauseContext) {
                    HuaweiDwsParser.MergeMatchedClauseContext matched = (HuaweiDwsParser.MergeMatchedClauseContext) clause;
                    if (matched.matchedCond != null) {
                        Set<ColumnInfo> cols = extractColumnsFromExpression(matched.matchedCond, mergeScope);
                        context.addCondition(ConditionType.WHERE, getOriginalText(matched.matchedCond), cols);
                    }
                    if (matched.matchedWhere != null) {
                        Set<ColumnInfo> cols = extractColumnsFromExpression(matched.matchedWhere, mergeScope);
                        context.addCondition(ConditionType.WHERE, getOriginalText(matched.matchedWhere), cols);
                    }
                    if (matched.updateAssignment() != null) {
                        for (HuaweiDwsParser.UpdateAssignmentContext assign : matched.updateAssignment()) {
                            processUpdateAssignment(assign, mergeScope);
                        }
                    }
                } else if (clause instanceof HuaweiDwsParser.MergeNotMatchedClauseContext) {
                    HuaweiDwsParser.MergeNotMatchedClauseContext notMatched = (HuaweiDwsParser.MergeNotMatchedClauseContext) clause;
                    if (notMatched.notMatchedCond != null) {
                        Set<ColumnInfo> cols = extractColumnsFromExpression(notMatched.notMatchedCond, mergeScope);
                        context.addCondition(ConditionType.WHERE, getOriginalText(notMatched.notMatchedCond), cols);
                    }
                    if (notMatched.notMatchedWhere != null) {
                        Set<ColumnInfo> cols = extractColumnsFromExpression(notMatched.notMatchedWhere, mergeScope);
                        context.addCondition(ConditionType.WHERE, getOriginalText(notMatched.notMatchedWhere), cols);
                    }
                    List<String> cols = notMatched.columnList() != null
                            ? extractColumnList(notMatched.columnList()) : Collections.emptyList();
                    if (cols.isEmpty() && context.getMetadataProvider() != null) {
                        List<String> metaCols = context.getMetadataProvider().getTableColumns(
                                targetTableInfo.getCatalog(), targetTableInfo.getDatabase(), targetTableInfo.getTable());
                        if (metaCols != null && !metaCols.isEmpty()) {
                            cols = metaCols;
                        }
                    }
                    List<HuaweiDwsParser.ExpressionOrDefaultContext> exprs = notMatched.expressionOrDefault();
                    for (int i = 0; i < exprs.size(); i++) {
                        String colName = i < cols.size() ? cols.get(i) : "col_" + i;
                        Set<ColumnInfo> srcCols = extractColumnsFromExpression(exprs.get(i), mergeScope);
                        mergeOrAddOutputColumn(mergeScope, colName, getOriginalText(exprs.get(i)), srcCols);
                    }
                }
            }
        }

        this.rootScope = mergeScope;
        return null;
    }

    private void processUpdateAssignment(HuaweiDwsParser.UpdateAssignmentContext assign, Scope scope) {
        if (assign instanceof HuaweiDwsParser.SingleUpdateAssignmentContext) {
            HuaweiDwsParser.SingleUpdateAssignmentContext single = (HuaweiDwsParser.SingleUpdateAssignmentContext) assign;
            List<String> keyParts = extractQualifiedName(single.targetCol);
            String colName = keyParts.get(keyParts.size() - 1);
            Set<ColumnInfo> srcCols = extractColumnsFromExpression(single.expressionOrDefault(), scope);
            mergeOrAddOutputColumn(scope, colName, getOriginalText(single.expressionOrDefault()), srcCols);
        } else if (assign instanceof HuaweiDwsParser.MultiUpdateAssignmentContext) {
            HuaweiDwsParser.MultiUpdateAssignmentContext multi = (HuaweiDwsParser.MultiUpdateAssignmentContext) assign;
            List<String> cols = extractColumnList(multi.columnList());
            if (multi.query() != null) {
                Scope subScope = analyzeQuery(multi.query(), scope);
                List<OutputColumn> outputs = subScope.getOutputColumns();
                for (int i = 0; i < cols.size(); i++) {
                    Set<ColumnInfo> srcCols = i < outputs.size()
                            ? new LinkedHashSet<>(outputs.get(i).getSourceColumns())
                            : Collections.emptySet();
                    String expr = i < outputs.size() ? outputs.get(i).getExpression() : getOriginalText(multi.query());
                    mergeOrAddOutputColumn(scope, cols.get(i), expr, srcCols);
                }
            } else if (multi.expression() != null) {
                Set<ColumnInfo> srcCols = extractColumnsFromExpression(multi.expression(), scope);
                String expr = getOriginalText(multi.expression());
                for (String col : cols) {
                    mergeOrAddOutputColumn(scope, col, expr, srcCols);
                }
            }
        }
    }

    private void mergeOrAddOutputColumn(Scope scope, String colName, String exprText, Set<ColumnInfo> srcCols) {
        for (OutputColumn existing : scope.getOutputColumns()) {
            if (existing.getName() != null && existing.getName().equalsIgnoreCase(colName)) {
                existing.getSourceColumns().addAll(srcCols);
                return;
            }
        }
        scope.addOutputColumn(OutputColumn.builder()
                .name(colName)
                .expression(exprText)
                .sourceColumns(new LinkedHashSet<>(srcCols))
                .build());
    }

    // ===================== Query & Scope Analysis =====================

    private Scope analyzeQuery(HuaweiDwsParser.QueryContext ctx, Scope parentScope) {
        Scope queryScope = new Scope(parentScope);
        if (ctx.withClause() != null) {
            registerCtes(ctx.withClause(), queryScope);
        }
        if (ctx.queryNoWith() != null) {
            return analyzeQueryNoWith(ctx.queryNoWith(), queryScope);
        }
        return queryScope;
    }

    private void registerCtes(HuaweiDwsParser.WithClauseContext withClause, Scope targetScope) {
        boolean isRecursive = withClause.RECURSIVE() != null;
        for (HuaweiDwsParser.CteDefinitionContext cte : withClause.cteDefinition()) {
            String cteName = cleanIdentifier(cte.name.getText());
            List<String> aliases = cte.columnList() != null
                    ? extractColumnList(cte.columnList()) : Collections.emptyList();

            Scope cteScope;
            if (isRecursive && cte.query() != null && cte.query().queryNoWith() != null
                    && cte.query().queryNoWith().queryTerm() instanceof HuaweiDwsParser.SetOperationContext) {
                HuaweiDwsParser.SetOperationContext setOp =
                        (HuaweiDwsParser.SetOperationContext) cte.query().queryNoWith().queryTerm();
                Scope innerParent = new Scope(targetScope);
                if (cte.query().withClause() != null) {
                    registerCtes(cte.query().withClause(), innerParent);
                }
                Scope baseScope = analyzeQueryTerm(setOp.left, innerParent);
                applyCteColumnAliases(baseScope, aliases);
                // 提前注册非递归基项，确保递归分支引用自身 CTE 时不会误判为物理表
                targetScope.registerCte(cteName, baseScope);
                Scope recursiveScope = analyzeQueryTerm(setOp.right, innerParent);
                cteScope = Scope.mergeSetOperation(baseScope, recursiveScope, innerParent);
            } else {
                cteScope = analyzeQuery(cte.query(), targetScope);
            }

            applyCteColumnAliases(cteScope, aliases);
            targetScope.registerCte(cteName, cteScope);
        }
    }

    private void applyCteColumnAliases(Scope cteScope, List<String> aliases) {
        if (aliases == null || aliases.isEmpty()) {
            return;
        }
        List<OutputColumn> outputs = cteScope.getOutputColumns();
        for (int i = 0; i < aliases.size() && i < outputs.size(); i++) {
            outputs.get(i).setName(aliases.get(i));
        }
    }

    private Scope analyzeQueryNoWith(HuaweiDwsParser.QueryNoWithContext ctx, Scope parentScope) {
        Scope termScope = analyzeQueryTerm(ctx.queryTerm(), parentScope);
        if (ctx.sortItem() != null && !ctx.sortItem().isEmpty()) {
            termScope.setAllowOutputAlias(true);
            Set<ColumnInfo> orderCols = new LinkedHashSet<>();
            List<String> exprTexts = new ArrayList<>();
            for (HuaweiDwsParser.SortItemContext item : ctx.sortItem()) {
                if (item.expression() != null) {
                    String text = getOriginalText(item.expression()).trim();
                    if (text.matches("\\d+")) {
                        orderCols.addAll(termScope.resolveOrdinal(Integer.parseInt(text)));
                    } else {
                        orderCols.addAll(extractColumnsFromExpression(item.expression(), termScope));
                    }
                    exprTexts.add(text);
                }
            }
            context.addCondition(ConditionType.ORDER_BY, String.join(", ", exprTexts), orderCols);
        }
        return termScope;
    }

    private Scope analyzeQueryTerm(HuaweiDwsParser.QueryTermContext ctx, Scope parentScope) {
        if (ctx instanceof HuaweiDwsParser.QueryTermDefaultContext) {
            return analyzeQueryPrimary(((HuaweiDwsParser.QueryTermDefaultContext) ctx).queryPrimary(), parentScope);
        } else if (ctx instanceof HuaweiDwsParser.SetOperationContext) {
            HuaweiDwsParser.SetOperationContext setOp = (HuaweiDwsParser.SetOperationContext) ctx;
            Scope left = analyzeQueryTerm(setOp.left, parentScope);
            Scope right = analyzeQueryTerm(setOp.right, parentScope);
            return Scope.mergeSetOperation(left, right, parentScope);
        }
        return new Scope(parentScope);
    }

    private Scope analyzeQueryPrimary(HuaweiDwsParser.QueryPrimaryContext ctx, Scope parentScope) {
        if (ctx instanceof HuaweiDwsParser.QueryPrimaryDefaultContext) {
            return analyzeQuerySpecification(
                    ((HuaweiDwsParser.QueryPrimaryDefaultContext) ctx).querySpecification(), parentScope);
        } else if (ctx instanceof HuaweiDwsParser.ParenthesizedQueryContext) {
            return analyzeQuery(((HuaweiDwsParser.ParenthesizedQueryContext) ctx).query(), parentScope);
        } else if (ctx instanceof HuaweiDwsParser.InlineValuesQueryContext) {
            HuaweiDwsParser.InlineValuesQueryContext vals = (HuaweiDwsParser.InlineValuesQueryContext) ctx;
            Scope valuesScope = new Scope(parentScope);
            if (vals.expressionList() != null && !vals.expressionList().isEmpty()) {
                List<HuaweiDwsParser.ExpressionContext> firstRow = vals.expressionList(0).expression();
                for (int i = 0; i < firstRow.size(); i++) {
                    Set<ColumnInfo> srcCols = new LinkedHashSet<>();
                    for (HuaweiDwsParser.ExpressionListContext row : vals.expressionList()) {
                        if (i < row.expression().size()) {
                            srcCols.addAll(extractColumnsFromExpression(row.expression(i), valuesScope));
                        }
                    }
                    valuesScope.addOutputColumn(OutputColumn.builder()
                            .name("column" + (i + 1))
                            .expression(getOriginalText(firstRow.get(i)))
                            .sourceColumns(srcCols)
                            .build());
                }
            }
            return valuesScope;
        }
        return new Scope(parentScope);
    }

    private Scope analyzeQuerySpecification(HuaweiDwsParser.QuerySpecificationContext ctx, Scope parentScope) {
        Scope specScope = new Scope(parentScope);

        // SELECT ... INTO target_table
        if (ctx.intoTarget != null) {
            List<String> parts = extractQualifiedName(ctx.intoTarget);
            registerTableFromParts(parts, null, OperatorType.CREATE_TABLE_AS_SELECT);
        }

        // 1. FROM / JOIN
        if (ctx.tableReferenceList() != null) {
            processTableReferenceList(ctx.tableReferenceList(), specScope);
        }

        // 1.5 收集当前查询块的命名 WINDOW 定义（供 SELECT / ORDER BY 中的 OVER windowName 使用）
        Map<String, HuaweiDwsParser.WindowSpecContext> prevNamedWindows = this.currentNamedWindows;
        if (ctx.windowDefinition() != null && !ctx.windowDefinition().isEmpty()) {
            Map<String, HuaweiDwsParser.WindowSpecContext> winMap = new LinkedHashMap<>();
            for (HuaweiDwsParser.WindowDefinitionContext wd : ctx.windowDefinition()) {
                if (wd.identifier() != null && wd.windowSpec() != null) {
                    winMap.put(cleanIdentifier(wd.identifier().getText()).toLowerCase(Locale.ROOT), wd.windowSpec());
                }
            }
            this.currentNamedWindows = winMap;
        } else {
            this.currentNamedWindows = Collections.emptyMap();
        }

        try {
            // 2. SELECT 投影列
            if (ctx.selectItem() != null) {
                for (HuaweiDwsParser.SelectItemContext item : ctx.selectItem()) {
                    if (item instanceof HuaweiDwsParser.SelectAllContext) {
                        HuaweiDwsParser.SelectAllContext all = (HuaweiDwsParser.SelectAllContext) item;
                        String qualifier = null;
                        if (all.qualifiedName() != null) {
                            List<String> parts = extractQualifiedName(all.qualifiedName());
                            qualifier = parts.get(parts.size() - 1);
                        }
                        for (OutputColumn col : specScope.expandStar(qualifier, context.getMetadataProvider())) {
                            specScope.addOutputColumn(col);
                        }
                    } else if (item instanceof HuaweiDwsParser.SelectSingleContext) {
                        HuaweiDwsParser.SelectSingleContext single = (HuaweiDwsParser.SelectSingleContext) item;
                        HuaweiDwsParser.ExpressionContext expr = single.expression();
                        Set<ColumnInfo> srcCols = extractColumnsFromExpression(expr, specScope);
                        String exprText = getOriginalText(expr);
                        String alias = single.alias != null
                                ? cleanIdentifier(single.alias.getText())
                                : inferExpressionName(expr, exprText);
                        specScope.addOutputColumn(OutputColumn.builder()
                                .name(alias)
                                .expression(exprText)
                                .sourceColumns(srcCols)
                                .build());
                    }
                }
            }

            // 2.5 DISTINCT ON (...) 去重条件字段
            if (ctx.distinctOnExprs != null) {
                Set<ColumnInfo> distinctCols = extractColumnsFromExpression(ctx.distinctOnExprs, specScope);
                context.addCondition(ConditionType.GROUP_BY,
                        "DISTINCT ON (" + getOriginalText(ctx.distinctOnExprs) + ")", distinctCols);
            }

            // 3. WHERE
            if (ctx.where != null) {
                Set<ColumnInfo> cols = extractColumnsFromExpression(ctx.where, specScope);
                context.addCondition(ConditionType.WHERE, getOriginalText(ctx.where), cols);
            }

            specScope.setAllowOutputAlias(true);

            // 4. GROUP BY
            if (ctx.groupingElement() != null && !ctx.groupingElement().isEmpty()) {
                Set<ColumnInfo> groupCols = new LinkedHashSet<>();
                List<String> exprTexts = new ArrayList<>();
                for (HuaweiDwsParser.GroupingElementContext ge : ctx.groupingElement()) {
                    String text = getOriginalText(ge).trim();
                    if (text.matches("\\d+")) {
                        groupCols.addAll(specScope.resolveOrdinal(Integer.parseInt(text)));
                    } else {
                        groupCols.addAll(extractColumnsFromExpression(ge, specScope));
                    }
                    exprTexts.add(text);
                }
                context.addCondition(ConditionType.GROUP_BY, String.join(", ", exprTexts), groupCols);
            }

            // 5. HAVING
            if (ctx.having != null) {
                Set<ColumnInfo> cols = extractColumnsFromExpression(ctx.having, specScope);
                context.addCondition(ConditionType.HAVING, getOriginalText(ctx.having), cols);
            }
        } finally {
            this.currentNamedWindows = prevNamedWindows;
        }

        return specScope;
    }

    // ===================== FROM & JOIN Processing =====================

    private void processTableReferenceList(HuaweiDwsParser.TableReferenceListContext listCtx, Scope scope) {
        for (HuaweiDwsParser.TableReferenceContext ref : listCtx.tableReference()) {
            processTableReference(ref, scope);
        }
    }

    private void processTableReference(HuaweiDwsParser.TableReferenceContext refCtx, Scope scope) {
        if (refCtx instanceof HuaweiDwsParser.TableRefDefaultContext) {
            processTablePrimary(((HuaweiDwsParser.TableRefDefaultContext) refCtx).tablePrimary(), scope);
        } else if (refCtx instanceof HuaweiDwsParser.JoinRelationContext) {
            HuaweiDwsParser.JoinRelationContext join = (HuaweiDwsParser.JoinRelationContext) refCtx;
            int beforeLeft = scope.getRelations().size();
            processTableReference(join.left, scope);
            processTablePrimary(join.right, scope);
            int afterRight = scope.getRelations().size();
            if (join.joinCriteria() instanceof HuaweiDwsParser.JoinOnCriteriaContext) {
                HuaweiDwsParser.JoinOnCriteriaContext onCtx = (HuaweiDwsParser.JoinOnCriteriaContext) join.joinCriteria();
                Set<ColumnInfo> cols = extractColumnsFromExpression(onCtx.expression(), scope);
                context.addCondition(ConditionType.JOIN_ON, getOriginalText(onCtx.expression()), cols);
            } else if (join.joinCriteria() instanceof HuaweiDwsParser.JoinUsingCriteriaContext) {
                HuaweiDwsParser.JoinUsingCriteriaContext usingCtx = (HuaweiDwsParser.JoinUsingCriteriaContext) join.joinCriteria();
                List<RelationSource> joinParticipants = scope.getRelations().subList(beforeLeft, afterRight);
                Set<ColumnInfo> allResolved = new LinkedHashSet<>();
                for (String col : extractColumnList(usingCtx.columnList())) {
                    Set<ColumnInfo> colResolved = new LinkedHashSet<>();
                    for (RelationSource r : joinParticipants) {
                        colResolved.addAll(r.resolveColumn(col));
                    }
                    scope.registerUsingColumn(col, colResolved);
                    allResolved.addAll(colResolved);
                }
                context.addCondition(ConditionType.JOIN_ON, getOriginalText(usingCtx), allResolved);
            }
        }
    }

    private void processTablePrimary(HuaweiDwsParser.TablePrimaryContext primary, Scope scope) {
        if (primary instanceof HuaweiDwsParser.TableNamePrimaryContext) {
            HuaweiDwsParser.TableNamePrimaryContext tnp = (HuaweiDwsParser.TableNamePrimaryContext) primary;
            List<String> parts = extractQualifiedName(tnp.qualifiedName());
            String alias = tnp.alias != null ? cleanIdentifier(tnp.alias.getText()) : null;
            List<String> colAliases = tnp.columnList() != null
                    ? extractColumnList(tnp.columnList()) : Collections.emptyList();
            RelationSource source = resolveQualifiedOrPhysicalRelation(parts, alias, colAliases, scope);
            scope.addRelation(alias != null ? alias : source.getAlias(), source);
        } else if (primary instanceof HuaweiDwsParser.SubqueryPrimaryContext) {
            HuaweiDwsParser.SubqueryPrimaryContext sq = (HuaweiDwsParser.SubqueryPrimaryContext) primary;
            String alias = sq.alias != null ? cleanIdentifier(sq.alias.getText()) : null;
            List<String> colAliases = sq.columnList() != null
                    ? extractColumnList(sq.columnList()) : Collections.emptyList();
            Scope subScope = analyzeQuery(sq.query(), scope);
            scope.addRelation(alias, new RelationSource.SubquerySource(subScope, alias, colAliases));
        } else if (primary instanceof HuaweiDwsParser.UnnestPrimaryContext) {
            HuaweiDwsParser.UnnestPrimaryContext up = (HuaweiDwsParser.UnnestPrimaryContext) primary;
            String alias = up.alias != null ? cleanIdentifier(up.alias.getText()) : null;
            List<String> colAliases;
            if (up.columnList() != null) {
                colAliases = extractColumnList(up.columnList());
            } else if (alias != null) {
                colAliases = Collections.singletonList(alias);
            } else {
                colAliases = Collections.singletonList("unnest");
            }
            Set<ColumnInfo> inputCols = extractColumnsFromExpression(up.expressionList(), scope);
            scope.addRelation(alias, new RelationSource.LateralViewSource(alias, colAliases, inputCols));
        } else if (primary instanceof HuaweiDwsParser.TableFunctionPrimaryContext) {
            HuaweiDwsParser.TableFunctionPrimaryContext tfp = (HuaweiDwsParser.TableFunctionPrimaryContext) primary;
            String alias = tfp.alias != null ? cleanIdentifier(tfp.alias.getText()) : null;
            List<String> colAliases;
            if (tfp.columnList() != null) {
                colAliases = extractColumnList(tfp.columnList());
            } else if (alias != null) {
                colAliases = Collections.singletonList(alias);
            } else {
                List<String> fnParts = extractQualifiedName(tfp.qualifiedName());
                colAliases = Collections.singletonList(fnParts.isEmpty() ? "col" : fnParts.get(fnParts.size() - 1));
            }
            Set<ColumnInfo> inputCols = tfp.expressionList() != null
                    ? extractColumnsFromExpression(tfp.expressionList(), scope)
                    : Collections.emptySet();
            scope.addRelation(alias, new RelationSource.LateralViewSource(alias, colAliases, inputCols));
        } else if (primary instanceof HuaweiDwsParser.ParenthesizedTablePrimaryContext) {
            processTableReferenceList(((HuaweiDwsParser.ParenthesizedTablePrimaryContext) primary).tableReferenceList(), scope);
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
        return new RelationSource.PhysicalTableSource(tableInfo, alias, colAliases);
    }

    // ===================== Expression Column Extraction =====================

    private String inferExpressionName(HuaweiDwsParser.ExpressionContext expr, String fallback) {
        if (expr == null || !(expr.booleanExpression() instanceof HuaweiDwsParser.PredicatedExprContext)) {
            return fallback;
        }
        HuaweiDwsParser.PredicatedContext pred =
                ((HuaweiDwsParser.PredicatedExprContext) expr.booleanExpression()).predicated();
        if (pred == null || pred.predicate() != null) {
            return fallback;
        }
        HuaweiDwsParser.ValueExpressionContext val = pred.valueExpression();
        while (val instanceof HuaweiDwsParser.TypeCastExprContext) {
            val = ((HuaweiDwsParser.TypeCastExprContext) val).valueExpression();
        }
        if (val instanceof HuaweiDwsParser.DereferenceExprContext) {
            return cleanIdentifier(((HuaweiDwsParser.DereferenceExprContext) val).fieldName.getText());
        }
        if (val instanceof HuaweiDwsParser.ValuePrimaryContext) {
            HuaweiDwsParser.PrimaryExpressionContext primary =
                    ((HuaweiDwsParser.ValuePrimaryContext) val).primaryExpression();
            if (primary instanceof HuaweiDwsParser.ColumnRefExprContext) {
                return cleanIdentifier(((HuaweiDwsParser.ColumnRefExprContext) primary).identifier().getText());
            }
        }
        return fallback;
    }

    private Set<ColumnInfo> extractColumnsFromExpression(ParserRuleContext exprCtx, Scope scope) {
        if (exprCtx == null) {
            return Collections.emptySet();
        }
        Set<ColumnInfo> result = new LinkedHashSet<>();

        new HuaweiDwsParserBaseVisitor<Void>() {
            @Override
            public Void visitDereferenceExpr(HuaweiDwsParser.DereferenceExprContext ctx) {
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
                if (ctx.base != null) {
                    visit(ctx.base);
                }
                return null;
            }

            @Override
            public Void visitColumnRefExpr(HuaweiDwsParser.ColumnRefExprContext ctx) {
                String colName = cleanIdentifier(ctx.identifier().getText());
                result.addAll(scope.resolveColumn(null, colName, context.getMetadataProvider()));
                return null;
            }

            @Override
            public Void visitTypeCastExpr(HuaweiDwsParser.TypeCastExprContext ctx) {
                if (ctx.valueExpression() != null) {
                    visit(ctx.valueExpression());
                }
                return null;
            }

            @Override
            public Void visitCastExpr(HuaweiDwsParser.CastExprContext ctx) {
                if (ctx.expression() != null) {
                    visit(ctx.expression());
                }
                return null;
            }

            @Override
            public Void visitCollateExpr(HuaweiDwsParser.CollateExprContext ctx) {
                if (ctx.valueExpression() != null) {
                    visit(ctx.valueExpression());
                }
                return null;
            }

            @Override
            public Void visitExtractExpr(HuaweiDwsParser.ExtractExprContext ctx) {
                if (ctx.expression() != null) {
                    visit(ctx.expression());
                }
                return null;
            }

            @Override
            public Void visitFunctionCallExpr(HuaweiDwsParser.FunctionCallExprContext ctx) {
                if (ctx.expressionList() != null) {
                    visit(ctx.expressionList());
                }
                if (ctx.sortItem() != null) {
                    for (HuaweiDwsParser.SortItemContext sortItem : ctx.sortItem()) {
                        visit(sortItem);
                    }
                }
                if (ctx.filterExpr != null) {
                    visit(ctx.filterExpr);
                }
                if (ctx.windowSpec() != null) {
                    visit(ctx.windowSpec());
                } else if (ctx.windowName != null) {
                    String winKey = cleanIdentifier(ctx.windowName.getText()).toLowerCase(Locale.ROOT);
                    HuaweiDwsParser.WindowSpecContext namedSpec = currentNamedWindows.get(winKey);
                    if (namedSpec != null) {
                        visit(namedSpec);
                    }
                }
                return null;
            }

            @Override
            public Void visitScalarSubqueryExpr(HuaweiDwsParser.ScalarSubqueryExprContext ctx) {
                Scope subScope = analyzeQuery(ctx.query(), scope);
                for (OutputColumn out : subScope.getOutputColumns()) {
                    result.addAll(out.getSourceColumns());
                }
                return null;
            }

            @Override
            public Void visitExistsExpr(HuaweiDwsParser.ExistsExprContext ctx) {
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
            public Void visitArraySubqueryExpr(HuaweiDwsParser.ArraySubqueryExprContext ctx) {
                Scope subScope = analyzeQuery(ctx.query(), scope);
                for (OutputColumn out : subScope.getOutputColumns()) {
                    result.addAll(out.getSourceColumns());
                }
                return null;
            }

            @Override
            public Void visitInSubqueryPredicate(HuaweiDwsParser.InSubqueryPredicateContext ctx) {
                Scope subScope = analyzeQuery(ctx.query(), scope);
                for (OutputColumn out : subScope.getOutputColumns()) {
                    result.addAll(out.getSourceColumns());
                }
                return null;
            }

            @Override
            public Void visitQuantifiedComparisonPredicate(HuaweiDwsParser.QuantifiedComparisonPredicateContext ctx) {
                if (ctx.query() != null) {
                    Scope subScope = analyzeQuery(ctx.query(), scope);
                    for (OutputColumn out : subScope.getOutputColumns()) {
                        result.addAll(out.getSourceColumns());
                    }
                } else if (ctx.expression() != null) {
                    visit(ctx.expression());
                }
                return null;
            }
        }.visit(exprCtx);

        return result;
    }

    private List<String> extractDereferenceChain(HuaweiDwsParser.ValueExpressionContext ctx) {
        if (ctx instanceof HuaweiDwsParser.DereferenceExprContext) {
            HuaweiDwsParser.DereferenceExprContext deref = (HuaweiDwsParser.DereferenceExprContext) ctx;
            List<String> baseChain = extractDereferenceChain(deref.base);
            if (!baseChain.isEmpty()) {
                baseChain.add(cleanIdentifier(deref.fieldName.getText()));
                return baseChain;
            }
            return Collections.emptyList();
        } else if (ctx instanceof HuaweiDwsParser.ValuePrimaryContext) {
            HuaweiDwsParser.PrimaryExpressionContext primary =
                    ((HuaweiDwsParser.ValuePrimaryContext) ctx).primaryExpression();
            if (primary instanceof HuaweiDwsParser.ColumnRefExprContext) {
                List<String> list = new ArrayList<>();
                list.add(cleanIdentifier(((HuaweiDwsParser.ColumnRefExprContext) primary).identifier().getText()));
                return list;
            }
        }
        return Collections.emptyList();
    }

    // ===================== Helpers =====================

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

    private List<String> extractQualifiedName(HuaweiDwsParser.QualifiedNameContext ctx) {
        if (ctx == null || ctx.identifier() == null) {
            return Collections.emptyList();
        }
        return ctx.identifier().stream()
                .map(id -> cleanIdentifier(id.getText()))
                .collect(Collectors.toList());
    }

    private List<String> extractColumnList(HuaweiDwsParser.ColumnListContext ctx) {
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
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return trimmed.substring(1, trimmed.length() - 1).replace("\"\"", "\"");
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
