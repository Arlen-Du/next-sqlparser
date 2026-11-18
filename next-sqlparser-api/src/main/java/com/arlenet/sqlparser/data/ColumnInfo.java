package com.arlenet.sqlparser.data;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(of = {"tableInfo", "columnName"})
public class ColumnInfo {

    private TableInfo tableInfo;

    private String columnName;

    private String alias;

    public ColumnInfo(TableInfo tableInfo, String columnName) {
        this.tableInfo = tableInfo;
        this.columnName = columnName;
    }

    public String getFullColumnName() {
        if (tableInfo != null && tableInfo.getTable() != null) {
            return tableInfo.getFullTableName() + "." + columnName;
        }
        return columnName;
    }
}
