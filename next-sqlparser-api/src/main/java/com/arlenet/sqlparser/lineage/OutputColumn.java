package com.arlenet.sqlparser.lineage;

import com.arlenet.sqlparser.data.ColumnInfo;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 查询作用域对外暴露的单个投影输出列（SELECT Item）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OutputColumn {
    /**
     * 对外暴露的列名（优先使用 AS 别名，无别名则使用原字段名或表达式文本）
     */
    private String name;

    /**
     * 原始表达式文本
     */
    private String expression;

    /**
     * 穿透到最底层物理表的来源字段集合
     */
    @Builder.Default
    private Set<ColumnInfo> sourceColumns = new LinkedHashSet<>();
}
