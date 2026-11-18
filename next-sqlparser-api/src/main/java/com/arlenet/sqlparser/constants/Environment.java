package com.arlenet.sqlparser.constants;

import com.arlenet.sqlparser.api.MetadataProvider;
import com.arlenet.sqlparser.enums.DatabaseType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Environment {
    private DatabaseType databaseType;
    private String defaultCatalog;
    private String defaultDatabase;
    private MetadataProvider metadataProvider;
}
