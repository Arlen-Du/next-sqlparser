package com.arlenet.sqlparser.constants;

import com.arlenet.sqlparser.enums.DatabaseType;
import lombok.Data;

@Data
public class Environment {
    private DatabaseType databaseType;
}
