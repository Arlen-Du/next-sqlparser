package com.arlenet.sqlparser.enums;

/**
 * 字段引用发生的位置（用于区分间接血缘/过滤关联条件）
 */
public enum ConditionType {
    JOIN_ON,
    WHERE,
    GROUP_BY,
    HAVING,
    ORDER_BY
}
