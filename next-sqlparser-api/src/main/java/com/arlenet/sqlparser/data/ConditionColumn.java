package com.arlenet.sqlparser.data;

import com.arlenet.sqlparser.enums.ConditionType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 关联/过滤/分组/排序条件及其涉及的物理表字段（间接血缘）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode
public class ConditionColumn {
    /**
     * 条件类型：JOIN_ON, WHERE, GROUP_BY, HAVING, ORDER_BY
     */
    private ConditionType conditionType;

    /**
     * 条件表达式文本（如 "u.id = o.user_id" 或 "o.amount > 100"）
     */
    private String expression;

    /**
     * 该条件中引用的底层物理表字段集合
     */
    @Builder.Default
    private Set<ColumnInfo> columns = new LinkedHashSet<>();
}
