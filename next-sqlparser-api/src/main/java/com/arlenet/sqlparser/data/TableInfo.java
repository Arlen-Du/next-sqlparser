package com.arlenet.sqlparser.data;

import com.arlenet.sqlparser.enums.OperatorType;
import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class TableInfo {
    private String catalog;

    private String database;

    private String table;

    private OperatorType operatorType;


}
