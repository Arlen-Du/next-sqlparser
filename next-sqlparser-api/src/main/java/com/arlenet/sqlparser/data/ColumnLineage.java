package com.arlenet.sqlparser.data;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 字段级血缘关系（一个目标字段可由多个上游物理表字段加工得到）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode
public class ColumnLineage {
    /**
     * 目标字段（若为纯 SELECT 语句，tableInfo 为虚拟结果表 RESULT）
     */
    private ColumnInfo targetColumn;

    /**
     * 上游来源物理表字段集合
     */
    @Builder.Default
    private Set<ColumnInfo> sourceColumns = new LinkedHashSet<>();

    /**
     * 转换表达式文本（如 "COALESCE(a.amt, 0) + b.fee"）
     */
    private String expression;
}
