package com.arlenet.sqlparser.data;

import com.arlenet.sqlparser.enums.ConditionType;
import com.arlenet.sqlparser.enums.OperatorType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * SQL 完整血缘解析结果（包含表清单、表级血缘、字段直接血缘、关联/过滤条件字段）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SqlLineageResult {
    /**
     * 当前 SQL 主操作类型（SELECT, INSERT, CREATE_TABLE_AS_SELECT, CREATE_VIEW 等）
     */
    private OperatorType operatorType;

    /**
     * SQL 涉及的所有物理表列表（含读写类型）
     */
    @Builder.Default
    private List<TableInfo> tables = new ArrayList<>();

    /**
     * 表级血缘（sourceTables -> targetTable）
     */
    private TableLineage tableLineage;

    /**
     * 字段级直接血缘列表（每个目标字段对应的上游物理表字段集合）
     */
    @Builder.Default
    private List<ColumnLineage> columnLineages = new ArrayList<>();

    /**
     * 字段级二元组边集合（兼容 LinageShip<ColumnInfo>(from, to) 格式）
     */
    @Builder.Default
    private List<LinageShip<ColumnInfo>> columnLineageEdges = new ArrayList<>();

    /**
     * 关联/过滤/分组/排序条件块列表（WHERE / JOIN ON / GROUP BY / HAVING / ORDER BY）
     */
    @Builder.Default
    private List<ConditionColumn> conditionColumns = new ArrayList<>();

    /**
     * 获取所有参与 JOIN_ON / WHERE / GROUP_BY / HAVING 等关联或过滤的去重物理表字段集合
     */
    public Set<ColumnInfo> getAllConditionColumnSet() {
        Set<ColumnInfo> result = new LinkedHashSet<>();
        if (conditionColumns != null) {
            for (ConditionColumn cc : conditionColumns) {
                if (cc.getColumns() != null) {
                    result.addAll(cc.getColumns());
                }
            }
        }
        return result;
    }

    /**
     * 按条件类型获取对应的物理表字段集合（如 ConditionType.JOIN_ON 或 ConditionType.WHERE）
     */
    public Set<ColumnInfo> getConditionColumnsByType(ConditionType type) {
        if (conditionColumns == null) {
            return new LinkedHashSet<>();
        }
        return conditionColumns.stream()
                .filter(c -> c.getConditionType() == type && c.getColumns() != null)
                .flatMap(c -> c.getColumns().stream())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
