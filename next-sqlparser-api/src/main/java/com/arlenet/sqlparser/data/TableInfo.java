package com.arlenet.sqlparser.data;

import com.arlenet.sqlparser.enums.OperatorType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(of = {"catalog", "database", "table", "operatorType"})
public class TableInfo {
    private String catalog;

    private String database;

    private String table;

    private String alias;

    private OperatorType operatorType;

    public TableInfo(String catalog, String database, String table, OperatorType operatorType) {
        this.catalog = catalog;
        this.database = database;
        this.table = table;
        this.operatorType = operatorType;
    }

    public String getFullTableName() {
        StringBuilder sb = new StringBuilder();
        if (catalog != null && !catalog.isEmpty()) {
            sb.append(catalog).append(".");
        }
        if (database != null && !database.isEmpty()) {
            sb.append(database).append(".");
        }
        sb.append(table);
        return sb.toString();
    }
}
