package com.arlenet.sqlparser.presto;

import com.arlenet.sqlparser.data.ColumnInfo;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.enums.ConditionType;
import com.arlenet.sqlparser.enums.OperatorType;
import com.arlenet.sqlparser.lineage.LineageContext;
import com.arlenet.sqlparser.lineage.OutputColumn;
import com.arlenet.sqlparser.lineage.RelationSource;
import com.arlenet.sqlparser.lineage.Scope;
import com.facebook.presto.sql.ExpressionFormatter;
import com.facebook.presto.sql.tree.AliasedRelation;
import com.facebook.presto.sql.tree.AllColumns;
import com.facebook.presto.sql.tree.AstVisitor;
import com.facebook.presto.sql.tree.ColumnDefinition;
import com.facebook.presto.sql.tree.CreateMaterializedView;
import com.facebook.presto.sql.tree.CreateTable;
import com.facebook.presto.sql.tree.CreateTableAsSelect;
import com.facebook.presto.sql.tree.CreateView;
import com.facebook.presto.sql.tree.DefaultExpressionTraversalVisitor;
import com.facebook.presto.sql.tree.Delete;
import com.facebook.presto.sql.tree.DereferenceExpression;
import com.facebook.presto.sql.tree.ExistsPredicate;
import com.facebook.presto.sql.tree.Expression;
import com.facebook.presto.sql.tree.GroupBy;
import com.facebook.presto.sql.tree.GroupingElement;
import com.facebook.presto.sql.tree.Identifier;
import com.facebook.presto.sql.tree.InPredicate;
import com.facebook.presto.sql.tree.Insert;
import com.facebook.presto.sql.tree.Join;
import com.facebook.presto.sql.tree.JoinCriteria;
import com.facebook.presto.sql.tree.JoinOn;
import com.facebook.presto.sql.tree.JoinUsing;
import com.facebook.presto.sql.tree.LambdaArgumentDeclaration;
import com.facebook.presto.sql.tree.LambdaExpression;
import com.facebook.presto.sql.tree.Lateral;
import com.facebook.presto.sql.tree.OrderBy;
import com.facebook.presto.sql.tree.QualifiedName;
import com.facebook.presto.sql.tree.Query;
import com.facebook.presto.sql.tree.QueryBody;
import com.facebook.presto.sql.tree.QuerySpecification;
import com.facebook.presto.sql.tree.Relation;
import com.facebook.presto.sql.tree.Row;
import com.facebook.presto.sql.tree.SampledRelation;
import com.facebook.presto.sql.tree.SelectItem;
import com.facebook.presto.sql.tree.SetOperation;
import com.facebook.presto.sql.tree.SingleColumn;
import com.facebook.presto.sql.tree.SortItem;
import com.facebook.presto.sql.tree.Statement;
import com.facebook.presto.sql.tree.SubqueryExpression;
import com.facebook.presto.sql.tree.Table;
import com.facebook.presto.sql.tree.TableElement;
import com.facebook.presto.sql.tree.TableSubquery;
import com.facebook.presto.sql.tree.Unnest;
import com.facebook.presto.sql.tree.Update;
import com.facebook.presto.sql.tree.UpdateAssignment;
import com.facebook.presto.sql.tree.Use;
import com.facebook.presto.sql.tree.Values;
import com.facebook.presto.sql.tree.With;
import com.facebook.presto.sql.tree.WithQuery;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Presto SQL AST 血缘分析访问器（基于 presto-parser 强类型 AST）
 */
public class PrestoSqlLineageAstVisitor extends AstVisitor<Void, Scope> {
    private final LineageContext context;
    private Scope rootScope;

    public PrestoSqlLineageAstVisitor(LineageContext context) {
        this.context = context;
        this.rootScope = new Scope(null, context.getSessionViews());
    }

    public Scope getRootScope() {
        return rootScope;
    }

    public void analyze(Statement statement) {
        process(statement, rootScope);
    }

    @Override
    protected Void visitQuery(Query node, Scope parentScope) {
        this.rootScope = analyzeQuery(node, parentScope);
        return null;
    }

    @Override
    protected Void visitInsert(Insert node, Scope parentScope) {
        registerQualifiedTable(node.getTarget(), null, OperatorType.INSERT);
        if (node.getColumns().isPresent()) {
            for (Identifier col : node.getColumns().get()) {
                context.getInsertTargetColumns().add(col.getValue());
            }
        }
        this.rootScope = analyzeQuery(node.getQuery(), parentScope);
        return null;
    }

    @Override
    protected Void visitCreateTableAsSelect(CreateTableAsSelect node, Scope parentScope) {
        registerQualifiedTable(node.getName(), null, OperatorType.CREATE_TABLE_AS_SELECT);
        if (node.getColumnAliases().isPresent()) {
            for (Identifier col : node.getColumnAliases().get()) {
                context.getInsertTargetColumns().add(col.getValue());
            }
        }
        this.rootScope = analyzeQuery(node.getQuery(), parentScope);
        return null;
    }

    @Override
    protected Void visitCreateTable(CreateTable node, Scope parentScope) {
        registerQualifiedTable(node.getName(), null, OperatorType.INSERT);
        for (TableElement element : node.getElements()) {
            if (element instanceof ColumnDefinition) {
                ColumnDefinition colDef = (ColumnDefinition) element;
                context.getInsertTargetColumns().add(colDef.getName().getValue());
            }
        }
        return null;
    }

    @Override
    protected Void visitCreateView(CreateView node, Scope parentScope) {
        TableInfo viewTable = registerQualifiedTable(node.getName(), null, OperatorType.CREATE_VIEW);
        this.rootScope = analyzeQuery(node.getQuery(), parentScope);
        context.registerSessionView(viewTable, this.rootScope);
        return null;
    }

    @Override
    protected Void visitCreateMaterializedView(CreateMaterializedView node, Scope parentScope) {
        TableInfo viewTable = registerQualifiedTable(node.getName(), null, OperatorType.CREATE_VIEW);
        this.rootScope = analyzeQuery(node.getQuery(), parentScope);
        context.registerSessionView(viewTable, this.rootScope);
        return null;
    }

    @Override
    protected Void visitUse(Use node, Scope parentScope) {
        node.getCatalog().ifPresent(cat -> context.setSwitchedCatalog(cat.getValue()));
        if (node.getSchema() != null) {
            context.setSwitchedDatabase(node.getSchema().getValue());
        }
        return null;
    }

    @Override
    protected Void visitDelete(Delete node, Scope parentScope) {
        TableInfo tableInfo = registerQualifiedTable(node.getTable().getName(), null, OperatorType.DELETE);
        Scope deleteScope = new Scope(parentScope);
        deleteScope.addRelation(tableInfo.getTable(), new RelationSource.PhysicalTableSource(tableInfo, null));
        if (node.getWhere().isPresent()) {
            Expression where = node.getWhere().get();
            Set<ColumnInfo> cols = extractColumnsFromExpression(where, deleteScope);
            context.addCondition(ConditionType.WHERE, formatExpr(where), cols);
        }
        this.rootScope = deleteScope;
        return null;
    }

    @Override
    protected Void visitUpdate(Update node, Scope parentScope) {
        TableInfo tableInfo = registerQualifiedTable(node.getTable().getName(), null, OperatorType.UPDATE);
        Scope updateScope = new Scope(parentScope);
        updateScope.addRelation(tableInfo.getTable(), new RelationSource.PhysicalTableSource(tableInfo, null));
        for (UpdateAssignment assign : node.getAssignments()) {
            String targetCol = assign.getName().getValue();
            Set<ColumnInfo> srcCols = extractColumnsFromExpression(assign.getValue(), updateScope);
            updateScope.addOutputColumn(OutputColumn.builder()
                    .name(targetCol)
                    .expression(formatExpr(assign.getValue()))
                    .sourceColumns(srcCols)
                    .build());
        }
        if (node.getWhere().isPresent()) {
            Expression where = node.getWhere().get();
            Set<ColumnInfo> cols = extractColumnsFromExpression(where, updateScope);
            context.addCondition(ConditionType.WHERE, formatExpr(where), cols);
        }
        this.rootScope = updateScope;
        return null;
    }

    private Scope analyzeQuery(Query query, Scope parentScope) {
        Scope queryScope = new Scope(parentScope);
        if (query.getWith().isPresent()) {
            With with = query.getWith().get();
            for (WithQuery wq : with.getQueries()) {
                String cteName = wq.getName().getValue();
                Scope cteScope = analyzeQuery(wq.getQuery(), queryScope);
                if (wq.getColumnNames().isPresent()) {
                    List<Identifier> colIds = wq.getColumnNames().get();
                    List<OutputColumn> outputs = cteScope.getOutputColumns();
                    for (int i = 0; i < colIds.size() && i < outputs.size(); i++) {
                        outputs.get(i).setName(colIds.get(i).getValue());
                    }
                }
                queryScope.registerCte(cteName, cteScope);
            }
        }
        Scope bodyScope = analyzeQueryBody(query.getQueryBody(), queryScope);
        if (query.getOrderBy().isPresent()) {
            bodyScope.setAllowOutputAlias(true);
            processOrderBy(query.getOrderBy().get(), bodyScope);
        }
        return bodyScope;
    }

    private Scope analyzeQueryBody(QueryBody body, Scope parentScope) {
        if (body instanceof QuerySpecification) {
            return analyzeQuerySpecification((QuerySpecification) body, parentScope);
        } else if (body instanceof SetOperation) {
            SetOperation setOp = (SetOperation) body;
            List<Relation> relations = setOp.getRelations();
            if (relations.isEmpty()) {
                return new Scope(parentScope);
            }
            Scope current = analyzeRelationAsScope(relations.get(0), parentScope);
            for (int i = 1; i < relations.size(); i++) {
                Scope right = analyzeRelationAsScope(relations.get(i), parentScope);
                current = Scope.mergeSetOperation(current, right, parentScope);
            }
            return current;
        } else if (body instanceof TableSubquery) {
            return analyzeQuery(((TableSubquery) body).getQuery(), parentScope);
        } else if (body instanceof Table) {
            Scope tableScope = new Scope(parentScope);
            Table t = (Table) body;
            RelationSource rel = resolveQualifiedOrPhysicalRelation(t.getName(), null, Collections.emptyList(), tableScope);
            tableScope.addRelation(rel.getAlias(), rel);
            for (OutputColumn col : tableScope.expandStar(null, context.getMetadataProvider())) {
                tableScope.addOutputColumn(col);
            }
            return tableScope;
        } else if (body instanceof Values) {
            Values values = (Values) body;
            Scope valuesScope = new Scope(parentScope);
            List<Expression> rows = values.getRows();
            if (!rows.isEmpty()) {
                Expression first = rows.get(0);
                if (first instanceof Row) {
                    int colCount = ((Row) first).getItems().size();
                    for (int i = 0; i < colCount; i++) {
                        Set<ColumnInfo> srcCols = new LinkedHashSet<>();
                        for (Expression r : rows) {
                            if (r instanceof Row && i < ((Row) r).getItems().size()) {
                                srcCols.addAll(extractColumnsFromExpression(((Row) r).getItems().get(i), valuesScope));
                            }
                        }
                        valuesScope.addOutputColumn(OutputColumn.builder()
                                .name("col_" + i)
                                .expression(formatExpr(((Row) first).getItems().get(i)))
                                .sourceColumns(srcCols)
                                .build());
                    }
                } else {
                    Set<ColumnInfo> srcCols = new LinkedHashSet<>();
                    for (Expression r : rows) {
                        srcCols.addAll(extractColumnsFromExpression(r, valuesScope));
                    }
                    valuesScope.addOutputColumn(OutputColumn.builder()
                            .name("col_0")
                            .expression(formatExpr(first))
                            .sourceColumns(srcCols)
                            .build());
                }
            }
            return valuesScope;
        }
        return new Scope(parentScope);
    }

    private Scope analyzeRelationAsScope(Relation relation, Scope parentScope) {
        if (relation instanceof QueryBody) {
            return analyzeQueryBody((QueryBody) relation, parentScope);
        }
        Scope s = new Scope(parentScope);
        processRelation(relation, s, null, Collections.emptyList());
        return s;
    }

    private Scope analyzeQuerySpecification(QuerySpecification spec, Scope parentScope) {
        Scope specScope = new Scope(parentScope);
        // 1. 解析 FROM / JOIN
        if (spec.getFrom().isPresent()) {
            processRelation(spec.getFrom().get(), specScope, null, Collections.emptyList());
        }
        // 2. 解析 SELECT 投影列
        if (spec.getSelect() != null) {
            for (SelectItem item : spec.getSelect().getSelectItems()) {
                if (item instanceof AllColumns) {
                    AllColumns all = (AllColumns) item;
                    String qualifier = null;
                    if (all.getPrefix().isPresent()) {
                        List<String> origParts = all.getPrefix().get().getOriginalParts();
                        qualifier = origParts.get(origParts.size() - 1);
                    }
                    for (OutputColumn col : specScope.expandStar(qualifier, context.getMetadataProvider())) {
                        specScope.addOutputColumn(col);
                    }
                } else if (item instanceof SingleColumn) {
                    SingleColumn sc = (SingleColumn) item;
                    Expression expr = sc.getExpression();
                    Set<ColumnInfo> srcCols = extractColumnsFromExpression(expr, specScope);
                    String exprText = formatExpr(expr);
                    String colName = sc.getAlias().isPresent()
                            ? sc.getAlias().get().getValue()
                            : inferExpressionName(expr, exprText);
                    specScope.addOutputColumn(OutputColumn.builder()
                            .name(colName)
                            .expression(exprText)
                            .sourceColumns(srcCols)
                            .build());
                }
            }
        }
        // 3. 解析 WHERE 过滤条件
        if (spec.getWhere().isPresent()) {
            Expression where = spec.getWhere().get();
            Set<ColumnInfo> cols = extractColumnsFromExpression(where, specScope);
            context.addCondition(ConditionType.WHERE, formatExpr(where), cols);
        }
        specScope.setAllowOutputAlias(true);
        // 4. 解析 GROUP BY
        if (spec.getGroupBy().isPresent()) {
            GroupBy groupBy = spec.getGroupBy().get();
            Set<ColumnInfo> cols = new LinkedHashSet<>();
            List<String> exprTexts = new ArrayList<>();
            for (GroupingElement elem : groupBy.getGroupingElements()) {
                for (Expression expr : elem.getExpressions()) {
                    String text = formatExpr(expr).trim();
                    if (text.matches("\\d+")) {
                        cols.addAll(specScope.resolveOrdinal(Integer.parseInt(text)));
                    } else {
                        cols.addAll(extractColumnsFromExpression(expr, specScope));
                    }
                    exprTexts.add(text);
                }
            }
            context.addCondition(ConditionType.GROUP_BY, String.join(", ", exprTexts), cols);
        }
        // 5. 解析 HAVING
        if (spec.getHaving().isPresent()) {
            Expression having = spec.getHaving().get();
            Set<ColumnInfo> cols = extractColumnsFromExpression(having, specScope);
            context.addCondition(ConditionType.HAVING, formatExpr(having), cols);
        }
        // 6. 解析 ORDER BY
        if (spec.getOrderBy().isPresent()) {
            processOrderBy(spec.getOrderBy().get(), specScope);
        }
        return specScope;
    }

    private void processOrderBy(OrderBy orderBy, Scope scope) {
        Set<ColumnInfo> cols = new LinkedHashSet<>();
        List<String> exprTexts = new ArrayList<>();
        for (SortItem item : orderBy.getSortItems()) {
            String text = formatExpr(item.getSortKey()).trim();
            if (text.matches("\\d+")) {
                cols.addAll(scope.resolveOrdinal(Integer.parseInt(text)));
            } else {
                cols.addAll(extractColumnsFromExpression(item.getSortKey(), scope));
            }
            exprTexts.add(text);
        }
        context.addCondition(ConditionType.ORDER_BY, String.join(", ", exprTexts), cols);
    }

    private void processRelation(Relation relation, Scope scope, String alias, List<String> colAliases) {
        if (relation instanceof AliasedRelation) {
            AliasedRelation ar = (AliasedRelation) relation;
            String relAlias = ar.getAlias().getValue();
            List<String> aliases = new ArrayList<>();
            if (ar.getColumnNames() != null) {
                for (Identifier id : ar.getColumnNames()) {
                    aliases.add(id.getValue());
                }
            }
            processRelation(ar.getRelation(), scope, relAlias, aliases);
        } else if (relation instanceof SampledRelation) {
            SampledRelation sr = (SampledRelation) relation;
            processRelation(sr.getRelation(), scope, alias, colAliases);
        } else if (relation instanceof Table) {
            Table table = (Table) relation;
            RelationSource source = resolveQualifiedOrPhysicalRelation(table.getName(), alias, colAliases, scope);
            scope.addRelation(alias != null ? alias : source.getAlias(), source);
        } else if (relation instanceof TableSubquery) {
            TableSubquery ts = (TableSubquery) relation;
            Scope subScope = analyzeQuery(ts.getQuery(), scope);
            scope.addRelation(alias, new RelationSource.SubquerySource(subScope, alias, colAliases));
        } else if (relation instanceof Lateral) {
            Lateral lat = (Lateral) relation;
            Scope subScope = analyzeQuery(lat.getQuery(), scope);
            scope.addRelation(alias, new RelationSource.SubquerySource(subScope, alias, colAliases));
        } else if (relation instanceof Unnest) {
            Unnest unnest = (Unnest) relation;
            Set<ColumnInfo> inputCols = new LinkedHashSet<>();
            for (Expression expr : unnest.getExpressions()) {
                inputCols.addAll(extractColumnsFromExpression(expr, scope));
            }
            List<String> effectiveCols = !colAliases.isEmpty() ? colAliases : Collections.singletonList("unnest_col");
            scope.addRelation(alias, new RelationSource.LateralViewSource(alias, effectiveCols, inputCols));
        } else if (relation instanceof Join) {
            Join join = (Join) relation;
            int beforeLeft = scope.getRelations().size();
            processRelation(join.getLeft(), scope, null, Collections.emptyList());
            processRelation(join.getRight(), scope, null, Collections.emptyList());
            int afterRight = scope.getRelations().size();
            if (join.getCriteria().isPresent()) {
                JoinCriteria criteria = join.getCriteria().get();
                if (criteria instanceof JoinOn) {
                    Expression onExpr = ((JoinOn) criteria).getExpression();
                    Set<ColumnInfo> cols = extractColumnsFromExpression(onExpr, scope);
                    context.addCondition(ConditionType.JOIN_ON, formatExpr(onExpr), cols);
                } else if (criteria instanceof JoinUsing) {
                    List<Identifier> usingCols = ((JoinUsing) criteria).getColumns();
                    List<RelationSource> joinParticipants = scope.getRelations().subList(beforeLeft, afterRight);
                    Set<ColumnInfo> allResolved = new LinkedHashSet<>();
                    List<String> colNames = new ArrayList<>();
                    for (Identifier id : usingCols) {
                        colNames.add(id.getValue());
                        Set<ColumnInfo> colResolved = new LinkedHashSet<>();
                        for (RelationSource r : joinParticipants) {
                            colResolved.addAll(r.resolveColumn(id.getValue()));
                        }
                        scope.registerUsingColumn(id.getValue(), colResolved);
                        allResolved.addAll(colResolved);
                    }
                    context.addCondition(ConditionType.JOIN_ON, "USING (" + String.join(", ", colNames) + ")", allResolved);
                }
            }
        }
    }

    private RelationSource resolveQualifiedOrPhysicalRelation(
            QualifiedName name, String alias, List<String> colAliases, Scope scope) {
        List<String> origParts = name.getOriginalParts();
        if (!origParts.isEmpty()) {
            String fullName = String.join(".", origParts);
            Scope cteScope = scope.findCte(fullName);
            if (cteScope == null && origParts.size() == 1) {
                cteScope = scope.findCte(origParts.get(0));
            }
            if (cteScope == null) {
                cteScope = context.findSessionView(origParts);
            }
            if (cteScope != null) {
                return new RelationSource.SubquerySource(
                        cteScope, alias != null ? alias : origParts.get(origParts.size() - 1), colAliases);
            }
        }
        TableInfo tableInfo = registerQualifiedTable(name, alias, OperatorType.SELECT);
        return new RelationSource.PhysicalTableSource(tableInfo, alias, colAliases);
    }

    private TableInfo registerQualifiedTable(QualifiedName name, String alias, OperatorType operatorType) {
        List<String> parts = name.getOriginalParts().stream()
                .map(this::cleanIdentifier)
                .collect(Collectors.toList());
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

    private String inferExpressionName(Expression expr, String fallback) {
        if (expr instanceof Identifier) {
            return ((Identifier) expr).getValue();
        } else if (expr instanceof DereferenceExpression) {
            return ((DereferenceExpression) expr).getField().getValue();
        }
        return fallback;
    }

    private Set<ColumnInfo> extractColumnsFromExpression(Expression expression, Scope scope) {
        if (expression == null) {
            return Collections.emptySet();
        }
        Set<ColumnInfo> result = new LinkedHashSet<>();
        Set<String> lambdaVars = new LinkedHashSet<>();

        new DefaultExpressionTraversalVisitor<Void, Void>() {
            @Override
            protected Void visitLambdaExpression(LambdaExpression node, Void ctx) {
                List<String> added = new ArrayList<>();
                for (LambdaArgumentDeclaration arg : node.getArguments()) {
                    String varName = arg.getName().getValue().toLowerCase();
                    lambdaVars.add(varName);
                    added.add(varName);
                }
                process(node.getBody(), ctx);
                lambdaVars.removeAll(added);
                return null;
            }

            @Override
            protected Void visitDereferenceExpression(DereferenceExpression node, Void ctx) {
                List<String> chain = extractDereferenceChain(node);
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
                return super.visitDereferenceExpression(node, ctx);
            }

            @Override
            protected Void visitIdentifier(Identifier node, Void ctx) {
                String colName = node.getValue();
                if (!lambdaVars.contains(colName.toLowerCase())) {
                    result.addAll(scope.resolveColumn(null, colName, context.getMetadataProvider()));
                }
                return null;
            }

            @Override
            protected Void visitSubqueryExpression(SubqueryExpression node, Void ctx) {
                Scope subScope = analyzeQuery(node.getQuery(), scope);
                for (OutputColumn out : subScope.getOutputColumns()) {
                    result.addAll(out.getSourceColumns());
                }
                return null;
            }

            @Override
            protected Void visitExists(ExistsPredicate node, Void ctx) {
                int condStart = context.getConditionColumns().size();
                process(node.getSubquery(), ctx);
                for (int i = condStart; i < context.getConditionColumns().size(); i++) {
                    result.addAll(context.getConditionColumns().get(i).getColumns());
                }
                return null;
            }

            @Override
            protected Void visitInPredicate(InPredicate node, Void ctx) {
                process(node.getValue(), ctx);
                process(node.getValueList(), ctx);
                return null;
            }
        }.process(expression, null);

        return result;
    }

    private List<String> extractDereferenceChain(Expression expr) {
        if (expr instanceof DereferenceExpression) {
            DereferenceExpression deref = (DereferenceExpression) expr;
            List<String> baseChain = extractDereferenceChain(deref.getBase());
            if (!baseChain.isEmpty()) {
                baseChain.add(deref.getField().getValue());
                return baseChain;
            }
            return Collections.emptyList();
        } else if (expr instanceof Identifier) {
            List<String> list = new ArrayList<>();
            list.add(((Identifier) expr).getValue());
            return list;
        }
        return Collections.emptyList();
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

    private String formatExpr(Expression expr) {
        if (expr == null) {
            return "";
        }
        return ExpressionFormatter.formatExpression(expr, Optional.empty());
    }
}
