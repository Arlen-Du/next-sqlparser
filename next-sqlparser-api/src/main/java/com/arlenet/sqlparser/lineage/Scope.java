package com.arlenet.sqlparser.lineage;

import com.arlenet.sqlparser.api.MetadataProvider;
import com.arlenet.sqlparser.data.ColumnInfo;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 查询作用域（每个 SELECT 查询块、子查询或 CTE 对应一个 Scope）
 */
@Getter
public class Scope {
    private final Scope parent;
    private final Map<String, Scope> cteMap = new LinkedHashMap<>();
    private final Map<String, RelationSource> aliasRelationMap = new LinkedHashMap<>();
    private final List<RelationSource> relations = new ArrayList<>();
    private final List<OutputColumn> outputColumns = new ArrayList<>();
    private final Map<String, Set<ColumnInfo>> usingColumnMap = new LinkedHashMap<>();
    @Setter
    private boolean allowOutputAlias = false;

    public Scope(Scope parent) {
        this.parent = parent;
    }

    public Scope(Scope parent, Map<String, Scope> initialCtes) {
        this.parent = parent;
        // 会话视图通过 LineageContext.findSessionView 按库/目录精确解析，避免跨库短名覆盖
    }

    public void registerCte(String name, Scope cteScope) {
        if (name != null && cteScope != null) {
            cteMap.put(name.toLowerCase(Locale.ROOT), cteScope);
        }
    }

    public Scope findCte(String name) {
        if (name == null) {
            return null;
        }
        String key = name.toLowerCase(Locale.ROOT);
        Scope cur = this;
        while (cur != null) {
            if (cur.cteMap.containsKey(key)) {
                return cur.cteMap.get(key);
            }
            cur = cur.parent;
        }
        return null;
    }

    public void addRelation(String nameOrAlias, RelationSource source) {
        relations.add(source);
        if (nameOrAlias != null && !nameOrAlias.isEmpty()) {
            aliasRelationMap.put(nameOrAlias.toLowerCase(Locale.ROOT), source);
        }
        if (source.getAlias() != null && !source.getAlias().isEmpty()) {
            aliasRelationMap.put(source.getAlias().toLowerCase(Locale.ROOT), source);
        }
        if (source instanceof RelationSource.PhysicalTableSource) {
            RelationSource.PhysicalTableSource pts = (RelationSource.PhysicalTableSource) source;
            if (pts.getTableInfo().getTable() != null) {
                aliasRelationMap.putIfAbsent(
                        pts.getTableInfo().getTable().toLowerCase(Locale.ROOT), source);
            }
        }
    }

    public RelationSource findRelation(String qualifier) {
        if (qualifier == null) {
            return null;
        }
        String key = qualifier.toLowerCase(Locale.ROOT);
        Scope cur = this;
        while (cur != null) {
            RelationSource rel = cur.aliasRelationMap.get(key);
            if (rel != null) {
                return rel;
            }
            cur = cur.parent;
        }
        return null;
    }

    public void addOutputColumn(OutputColumn outputColumn) {
        outputColumns.add(outputColumn);
    }

    public void registerUsingColumn(String columnName, Set<ColumnInfo> resolvedColumns) {
        if (columnName != null && resolvedColumns != null && !resolvedColumns.isEmpty()) {
            usingColumnMap.computeIfAbsent(columnName.toLowerCase(Locale.ROOT), k -> new LinkedHashSet<>())
                    .addAll(resolvedColumns);
        }
    }

    /**
     * 解析 GROUP BY 1 / ORDER BY 2 等按位置序号引用的 SELECT 输出列
     */
    public Set<ColumnInfo> resolveOrdinal(int oneBasedIndex) {
        int idx = oneBasedIndex - 1;
        if (idx >= 0 && idx < outputColumns.size()) {
            return new LinkedHashSet<>(outputColumns.get(idx).getSourceColumns());
        }
        return new LinkedHashSet<>();
    }

    /**
     * 解析字段引用（支持带表前缀 qualifier.columnName 或无前缀 columnName）
     */
    public Set<ColumnInfo> resolveColumn(String qualifier, String columnName, MetadataProvider metadataProvider) {
        if (columnName == null) {
            return new LinkedHashSet<>();
        }
        if (qualifier != null && !qualifier.isEmpty()) {
            RelationSource rel = findRelation(qualifier);
            if (rel != null) {
                return rel.resolveColumn(columnName, metadataProvider);
            }
            return new LinkedHashSet<>();
        }

        // 1. 优先检查是否有 LateralView 虚拟列匹配
        for (RelationSource rel : relations) {
            if (rel instanceof RelationSource.LateralViewSource && rel.hasColumn(columnName, metadataProvider)) {
                return rel.resolveColumn(columnName, metadataProvider);
            }
        }

        // JOIN USING 明确限定了该合并列的来源关系，优先于表元数据的同名列匹配。
        Set<ColumnInfo> usingResolved = usingColumnMap.get(columnName.toLowerCase(Locale.ROOT));
        if (usingResolved != null && !usingResolved.isEmpty()) {
            return new LinkedHashSet<>(usingResolved);
        }

        // 2. 检查当前 Scope 中明确声明拥有该列的子查询/CTE 或带 Metadata 的物理表
        List<RelationSource> matchedRelations = new ArrayList<>();
        for (RelationSource rel : relations) {
            if (rel.hasColumn(columnName, metadataProvider)) {
                matchedRelations.add(rel);
            }
        }
        if (!matchedRelations.isEmpty()) {
            Set<ColumnInfo> resolved = new LinkedHashSet<>();
            for (RelationSource rel : matchedRelations) {
                resolved.addAll(rel.resolveColumn(columnName, metadataProvider));
            }
            return resolved;
        }

        // 3. 若处于 GROUP BY / HAVING / ORDER BY 阶段，优先匹配当前 SELECT 列表中已定义的列别名
        if (allowOutputAlias) {
            for (OutputColumn out : outputColumns) {
                if (out.getName() != null && out.getName().equalsIgnoreCase(columnName)) {
                    return new LinkedHashSet<>(out.getSourceColumns());
                }
            }
        }

        // 4. 在退化绑定到未知结构的当前表之前，先检查外层祖先 Scope 是否明确拥有该列（相关子查询引用外层 CTE/子查询或带元数据表）
        if (parent != null) {
            Set<ColumnInfo> ancestorExplicit = parent.resolveExplicitColumn(columnName, metadataProvider);
            if (!ancestorExplicit.isEmpty()) {
                return ancestorExplicit;
            }
        }

        // 5. 收集当前未知完整列结构的主数据源（未注入元数据的物理表或含未展开 * 的子查询）
        List<RelationSource> unknownSchemaRelations = new ArrayList<>();
        List<RelationSource> primaryRelations = new ArrayList<>();
        for (RelationSource rel : relations) {
            if (!(rel instanceof RelationSource.LateralViewSource)) {
                primaryRelations.add(rel);
                if (!rel.hasKnownSchema(metadataProvider)) {
                    unknownSchemaRelations.add(rel);
                }
            }
        }
        if (unknownSchemaRelations.size() == 1) {
            return unknownSchemaRelations.get(0).resolveColumn(columnName, metadataProvider);
        }

        // 6. 检查当前 SELECT 输出列别名兜底
        for (OutputColumn out : outputColumns) {
            if (out.getName() != null && out.getName().equalsIgnoreCase(columnName)) {
                return new LinkedHashSet<>(out.getSourceColumns());
            }
        }

        // 7. 多表未知结构时关联到所有未知结构的候选数据源
        if (!unknownSchemaRelations.isEmpty()) {
            Set<ColumnInfo> fallback = new LinkedHashSet<>();
            for (RelationSource rel : unknownSchemaRelations) {
                fallback.addAll(rel.resolveColumn(columnName, metadataProvider));
            }
            if (!fallback.isEmpty()) {
                return fallback;
            }
        }

        // 8. 当前查询块所有表均已知列结构且不含该列（或无 FROM 表）：向上层父 Scope 查找（相关子查询 Correlated Subquery）
        if (parent != null) {
            return parent.resolveColumn(null, columnName, metadataProvider);
        }

        // 9. 顶层查询兜底（容忍元数据不完整场景）
        Set<ColumnInfo> rootFallback = new LinkedHashSet<>();
        for (RelationSource rel : primaryRelations) {
            rootFallback.addAll(rel.resolveColumn(columnName, metadataProvider));
        }
        return rootFallback;
    }

    private Set<ColumnInfo> resolveExplicitColumn(String columnName, MetadataProvider metadataProvider) {
        for (RelationSource rel : relations) {
            if (rel instanceof RelationSource.LateralViewSource && rel.hasColumn(columnName, metadataProvider)) {
                return rel.resolveColumn(columnName);
            }
        }
        Set<ColumnInfo> usingResolved = usingColumnMap.get(columnName.toLowerCase(Locale.ROOT));
        if (usingResolved != null && !usingResolved.isEmpty()) {
            return new LinkedHashSet<>(usingResolved);
        }
        Set<ColumnInfo> matched = new LinkedHashSet<>();
        for (RelationSource rel : relations) {
            if (rel.hasColumn(columnName, metadataProvider)) {
                matched.addAll(rel.resolveColumn(columnName));
            }
        }
        if (!matched.isEmpty()) {
            return matched;
        }
        if (parent != null) {
            return parent.resolveExplicitColumn(columnName, metadataProvider);
        }
        return new LinkedHashSet<>();
    }

    /**
     * 展开 SELECT * 或 SELECT t.*
     */
    public List<OutputColumn> expandStar(String qualifier, MetadataProvider metadataProvider) {
        if (qualifier != null && !qualifier.isEmpty()) {
            RelationSource rel = findRelation(qualifier);
            if (rel != null) {
                return rel.expandStar(metadataProvider);
            }
            return new ArrayList<>();
        }
        List<OutputColumn> result = new ArrayList<>();
        for (RelationSource rel : relations) {
            if (!(rel instanceof RelationSource.LateralViewSource)) {
                result.addAll(rel.expandStar(metadataProvider));
            }
        }
        return result;
    }

    /**
     * 合并集合操作（UNION / INTERSECT / EXCEPT）左右两个 Scope 的输出列
     */
    public static Scope mergeSetOperation(Scope left, Scope right, Scope parent) {
        Scope merged = new Scope(parent);
        List<OutputColumn> leftCols = left.getOutputColumns();
        List<OutputColumn> rightCols = right.getOutputColumns();
        int max = Math.max(leftCols.size(), rightCols.size());
        for (int i = 0; i < max; i++) {
            OutputColumn l = i < leftCols.size() ? leftCols.get(i) : null;
            OutputColumn r = i < rightCols.size() ? rightCols.get(i) : null;
            String name = l != null ? l.getName() : (r != null ? r.getName() : "col_" + i);
            String expr = l != null && r != null
                    ? l.getExpression() + " UNION " + r.getExpression()
                    : (l != null ? l.getExpression() : (r != null ? r.getExpression() : ""));
            Set<ColumnInfo> sources = new LinkedHashSet<>();
            if (l != null && l.getSourceColumns() != null) {
                sources.addAll(l.getSourceColumns());
            }
            if (r != null && r.getSourceColumns() != null) {
                sources.addAll(r.getSourceColumns());
            }
            merged.addOutputColumn(OutputColumn.builder()
                    .name(name)
                    .expression(expr)
                    .sourceColumns(sources)
                    .build());
        }
        return merged;
    }
}
