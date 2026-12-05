package com.arlenet.sqlparser.lineage;

import com.arlenet.sqlparser.api.MetadataProvider;
import com.arlenet.sqlparser.data.ColumnInfo;
import com.arlenet.sqlparser.data.TableInfo;
import com.arlenet.sqlparser.enums.OperatorType;
import lombok.Getter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 查询块（FROM / JOIN / LATERAL VIEW）中的数据源抽象
 */
public interface RelationSource {

    /**
     * 数据源别名或表名
     */
    String getAlias();

    default boolean hasKnownSchema(MetadataProvider metadataProvider) {
        return false;
    }

    /**
     * 判断该数据源是否明确包含指定列名（用于无表前缀字段消歧）
     */
    boolean hasColumn(String columnName, MetadataProvider metadataProvider);

    /**
     * 解析指定列名对应的底层物理表字段集合
     */
    Set<ColumnInfo> resolveColumn(String columnName);

    /**
     * 解析指定列名对应的底层物理表字段集合（支持物理表列别名通过 MetadataProvider 还原真实列名）
     */
    default Set<ColumnInfo> resolveColumn(String columnName, MetadataProvider metadataProvider) {
        return resolveColumn(columnName);
    }

    /**
     * 展开 SELECT * 或 SELECT alias.* 时的所有输出列
     */
    List<OutputColumn> expandStar(MetadataProvider metadataProvider);

    /**
     * 物理表数据源
     */
    @Getter
    class PhysicalTableSource implements RelationSource {
        private final TableInfo tableInfo;
        private final String alias;
        private final List<String> columnAliases;

        public PhysicalTableSource(TableInfo tableInfo, String alias) {
            this(tableInfo, alias, Collections.emptyList());
        }

        public PhysicalTableSource(TableInfo tableInfo, String alias, List<String> columnAliases) {
            this.tableInfo = tableInfo;
            this.alias = alias != null ? alias : tableInfo.getTable();
            this.columnAliases = columnAliases != null ? columnAliases : Collections.emptyList();
        }

        @Override
        public boolean hasKnownSchema(MetadataProvider metadataProvider) {
            if (!columnAliases.isEmpty()) {
                return true;
            }
            if (metadataProvider == null) {
                return false;
            }
            List<String> cols = metadataProvider.getTableColumns(
                    tableInfo.getCatalog(), tableInfo.getDatabase(), tableInfo.getTable());
            return cols != null && !cols.isEmpty();
        }

        @Override
        public boolean hasColumn(String columnName, MetadataProvider metadataProvider) {
            if (!columnAliases.isEmpty()) {
                for (String ca : columnAliases) {
                    if (ca.equalsIgnoreCase(columnName)) {
                        return true;
                    }
                }
            }
            if (metadataProvider == null) {
                return false;
            }
            List<String> cols = metadataProvider.getTableColumns(
                    tableInfo.getCatalog(), tableInfo.getDatabase(), tableInfo.getTable());
            if (cols != null) {
                for (int i = 0; i < cols.size(); i++) {
                    if (i >= columnAliases.size() && cols.get(i).equalsIgnoreCase(columnName)) {
                        return true;
                    }
                }
            }
            return false;
        }

        @Override
        public Set<ColumnInfo> resolveColumn(String columnName) {
            Set<ColumnInfo> set = new LinkedHashSet<>();
            set.add(new ColumnInfo(
                    new TableInfo(tableInfo.getCatalog(), tableInfo.getDatabase(), tableInfo.getTable(), OperatorType.SELECT),
                    columnName));
            return set;
        }

        @Override
        public Set<ColumnInfo> resolveColumn(String columnName, MetadataProvider metadataProvider) {
            if (!columnAliases.isEmpty() && metadataProvider != null) {
                List<String> metaCols = metadataProvider.getTableColumns(
                        tableInfo.getCatalog(), tableInfo.getDatabase(), tableInfo.getTable());
                if (metaCols != null) {
                    for (int i = 0; i < columnAliases.size() && i < metaCols.size(); i++) {
                        if (columnAliases.get(i).equalsIgnoreCase(columnName)) {
                            return resolveColumn(metaCols.get(i));
                        }
                    }
                }
            }
            return resolveColumn(columnName);
        }

        @Override
        public List<OutputColumn> expandStar(MetadataProvider metadataProvider) {
            List<OutputColumn> list = new ArrayList<>();
            if (metadataProvider != null) {
                List<String> cols = metadataProvider.getTableColumns(
                        tableInfo.getCatalog(), tableInfo.getDatabase(), tableInfo.getTable());
                if (cols != null && !cols.isEmpty()) {
                    for (int i = 0; i < cols.size(); i++) {
                        String realCol = cols.get(i);
                        String exposed = i < columnAliases.size() ? columnAliases.get(i) : realCol;
                        list.add(OutputColumn.builder()
                                .name(exposed)
                                .expression(exposed)
                                .sourceColumns(resolveColumn(realCol))
                                .build());
                    }
                    return list;
                }
            }
            if (!columnAliases.isEmpty()) {
                for (String ca : columnAliases) {
                    list.add(OutputColumn.builder()
                            .name(ca)
                            .expression(ca)
                            .sourceColumns(resolveColumn(ca))
                            .build());
                }
                return list;
            }
            list.add(OutputColumn.builder()
                    .name("*")
                    .expression(alias + ".*")
                    .sourceColumns(resolveColumn("*"))
                    .build());
            return list;
        }
    }

    /**
     * 子查询或 CTE 数据源
     */
    @Getter
    class SubquerySource implements RelationSource {
        private final Scope subqueryScope;
        private final String alias;
        private final List<String> columnAliases;

        public SubquerySource(Scope subqueryScope, String alias) {
            this(subqueryScope, alias, Collections.emptyList());
        }

        public SubquerySource(Scope subqueryScope, String alias, List<String> columnAliases) {
            this.subqueryScope = subqueryScope;
            this.alias = alias;
            this.columnAliases = columnAliases != null ? columnAliases : Collections.emptyList();
        }

        @Override
        public boolean hasKnownSchema(MetadataProvider metadataProvider) {
            if (!columnAliases.isEmpty()) {
                return true;
            }
            for (OutputColumn out : subqueryScope.getOutputColumns()) {
                if ("*".equals(out.getName())) {
                    return false;
                }
            }
            return !subqueryScope.getOutputColumns().isEmpty();
        }

        @Override
        public boolean hasColumn(String columnName, MetadataProvider metadataProvider) {
            if (!columnAliases.isEmpty()) {
                for (String ca : columnAliases) {
                    if (ca.equalsIgnoreCase(columnName)) {
                        return true;
                    }
                }
            }
            List<OutputColumn> outputs = subqueryScope.getOutputColumns();
            for (int i = 0; i < outputs.size(); i++) {
                OutputColumn out = outputs.get(i);
                if ("*".equals(out.getName())) {
                    return true;
                }
                if (i >= columnAliases.size() && out.getName() != null && out.getName().equalsIgnoreCase(columnName)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public Set<ColumnInfo> resolveColumn(String columnName) {
            List<OutputColumn> outputs = subqueryScope.getOutputColumns();
            if (!columnAliases.isEmpty()) {
                for (int i = 0; i < columnAliases.size() && i < outputs.size(); i++) {
                    if (columnAliases.get(i).equalsIgnoreCase(columnName)) {
                        return new LinkedHashSet<>(outputs.get(i).getSourceColumns());
                    }
                }
            }
            for (OutputColumn out : outputs) {
                if (out.getName() != null && out.getName().equalsIgnoreCase(columnName)) {
                    return new LinkedHashSet<>(out.getSourceColumns());
                }
            }
            // 若内层子查询包含未展开的通配符 *，则将当前列名穿透到内层的源物理表
            Set<ColumnInfo> wildcardResolved = new LinkedHashSet<>();
            for (OutputColumn out : outputs) {
                if ("*".equals(out.getName())) {
                    for (ColumnInfo src : out.getSourceColumns()) {
                        if ("*".equals(src.getColumnName())) {
                            wildcardResolved.add(new ColumnInfo(src.getTableInfo(), columnName));
                        } else {
                            wildcardResolved.add(src);
                        }
                    }
                }
            }
            return wildcardResolved;
        }

        @Override
        public List<OutputColumn> expandStar(MetadataProvider metadataProvider) {
            List<OutputColumn> expanded = new ArrayList<>();
            List<OutputColumn> outputs = subqueryScope.getOutputColumns();
            for (int i = 0; i < outputs.size(); i++) {
                OutputColumn out = outputs.get(i);
                String exposedName = (i < columnAliases.size()) ? columnAliases.get(i) : out.getName();
                expanded.add(OutputColumn.builder()
                        .name(exposedName)
                        .expression(out.getExpression())
                        .sourceColumns(new LinkedHashSet<>(out.getSourceColumns()))
                        .build());
            }
            return expanded;
        }
    }

    /**
     * 虚拟列生成器数据源（用于 Spark LATERAL VIEW EXPLODE 或 Presto UNNEST）
     */
    @Getter
    class LateralViewSource implements RelationSource {
        private final String tableAlias;
        private final List<String> columnAliases;
        private final Set<ColumnInfo> inputSourceColumns;

        public LateralViewSource(String tableAlias, List<String> columnAliases, Set<ColumnInfo> inputSourceColumns) {
            this.tableAlias = tableAlias;
            this.columnAliases = columnAliases != null ? columnAliases : Collections.emptyList();
            this.inputSourceColumns = inputSourceColumns != null ? inputSourceColumns : Collections.emptySet();
        }

        @Override
        public String getAlias() {
            return tableAlias;
        }

        @Override
        public boolean hasKnownSchema(MetadataProvider metadataProvider) {
            return true;
        }

        @Override
        public boolean hasColumn(String columnName, MetadataProvider metadataProvider) {
            for (String col : columnAliases) {
                if (col.equalsIgnoreCase(columnName)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public Set<ColumnInfo> resolveColumn(String columnName) {
            for (String col : columnAliases) {
                if (col.equalsIgnoreCase(columnName)) {
                    return new LinkedHashSet<>(inputSourceColumns);
                }
            }
            return Collections.emptySet();
        }

        @Override
        public List<OutputColumn> expandStar(MetadataProvider metadataProvider) {
            List<OutputColumn> list = new ArrayList<>();
            for (String col : columnAliases) {
                list.add(OutputColumn.builder()
                        .name(col)
                        .expression(col)
                        .sourceColumns(new LinkedHashSet<>(inputSourceColumns))
                        .build());
            }
            return list;
        }
    }
}
