package com.arlenet.sqlparser.data;

import com.arlenet.sqlparser.enums.OperatorType;
import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class ColumnInfo {

    private TableInfo tableInfo;

    private String columnName;


}
