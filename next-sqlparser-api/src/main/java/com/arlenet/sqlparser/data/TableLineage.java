package com.arlenet.sqlparser.data;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 表级血缘关系
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode
public class TableLineage {
    /**
     * 目标写入表（纯 SELECT 查询时为 null）
     */
    private TableInfo targetTable;

    /**
     * 上游来源物理表集合
     */
    @Builder.Default
    private Set<TableInfo> sourceTables = new LinkedHashSet<>();
}
