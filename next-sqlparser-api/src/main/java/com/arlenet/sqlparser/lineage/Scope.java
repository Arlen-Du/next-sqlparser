package com.arlenet.sqlparser.lineage;

import com.arlenet.sqlparser.api.MetadataProvider;
import com.arlenet.sqlparser.data.ColumnInfo;
import lombok.Getter;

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

    public Scope(Scope parent) {
        this.parent = parent;
    }

    public Scope(Scope parent, Map<String, Scope> initialCtes) {
        this.parent = parent;
        if (initialCtes != null) {
            this.cteMap.putAll(initialCtes);
        }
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
     * 解析字段引用（支持带表前缀 qualifier.columnName 或无前缀 columnName）
     */
    public Set<ColumnInfo> resolveColumn(String qualifier, String columnName, MetadataProvider metadataProvider) {
        if (columnName == null) {
            return new LinkedHashSet<>();
        }
        if (qualifier != null && !qualifier.isEmpty()) {
            RelationSource rel = findRelation(qualifier);
            if (rel != null) {
                return rel.resolveColumn(columnName);
            }
            return new LinkedHashSet<>();
        }

        // 1. 优先检查是否有 LateralView 虚拟列匹配
        for (RelationSource rel : relations) {
            if (rel instanceof RelationSource.LateralViewSource && rel.hasColumn(columnName, metadataProvider)) {
                return rel.resolveColumn(columnName);
            }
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
                resolved.addAll(rel.resolveColumn(columnName));
            }
            return resolved;
        }

        // 2.5 检查 JOIN USING 显式关联列（避免多表 JOIN 时误归属到未参与该 USING 的其他表）
        Set<ColumnInfo> usingResolved = usingColumnMap.get(columnName.toLowerCase(Locale.ROOT));
        if (usingResolved != null && !usingResolved.isEmpty()) {
            return new LinkedHashSet<>(usingResolved);
        }

        // 3. 若当前查询只有一个非 LateralView 数据源，直接绑定到该数据源
        List<RelationSource> primaryRelations = new ArrayList<>();
        for (RelationSource rel : relations) {
            if (!(rel instanceof RelationSource.LateralViewSource)) {
                primaryRelations.add(rel);
            }
        }
        if (primaryRelations.size() == 1) {
            return primaryRelations.get(0).resolveColumn(columnName);
        }

        // 4. 若同一 SELECT 块中后面（或前面）定义了同名列别名（例如 GROUP BY / HAVING / ORDER BY 引用 SELECT 别名）
        for (OutputColumn out : outputColumns) {
            if (out.getName() != null && out.getName().equalsIgnoreCase(columnName)) {
                return new LinkedHashSet<>(out.getSourceColumns());
            }
        }

        // 5. 多表关联但未写表前缀且无 Metadata 时：优先尝试在子查询中匹配，否则关联到未知归属的所有候选物理表
        Set<ColumnInfo> fallback = new LinkedHashSet<>();
        for (RelationSource rel : primaryRelations) {
            fallback.addAll(rel.resolveColumn(columnName));
        }
        if (!fallback.isEmpty()) {
            return fallback;
        }

        // 6. 向上层父 Scope 查找（相关子查询 Correlated Subquery）
        if (parent != null) {
            return parent.resolveColumn(null, columnName, metadataProvider);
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
