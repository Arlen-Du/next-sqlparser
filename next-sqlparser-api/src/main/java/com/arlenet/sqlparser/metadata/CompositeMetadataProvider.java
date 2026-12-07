package com.arlenet.sqlparser.metadata;

import com.arlenet.sqlparser.api.MetadataProvider;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * 责任链组合式元数据提供者：按注册顺序依次查询，返回首个非空字段列表
 */
public class CompositeMetadataProvider implements MetadataProvider {

    private final List<MetadataProvider> providers;

    public CompositeMetadataProvider(MetadataProvider... providers) {
        this(providers == null ? Collections.emptyList() : Arrays.asList(providers));
    }

    public CompositeMetadataProvider(Collection<? extends MetadataProvider> providers) {
        List<MetadataProvider> flattened = new ArrayList<>();
        if (providers != null) {
            for (MetadataProvider p : providers) {
                if (p == null) {
                    continue;
                }
                if (p instanceof CompositeMetadataProvider) {
                    flattened.addAll(((CompositeMetadataProvider) p).providers);
                } else {
                    flattened.add(p);
                }
            }
        }
        this.providers = Collections.unmodifiableList(flattened);
    }

    public List<MetadataProvider> getProviders() {
        return providers;
    }

    @Override
    public List<String> getTableColumns(String catalog, String database, String table) {
        if (table == null || table.trim().isEmpty()) {
            return Collections.emptyList();
        }
        for (MetadataProvider provider : providers) {
            List<String> cols = provider.getTableColumns(catalog, database, table);
            if (cols != null && !cols.isEmpty()) {
                return cols;
            }
        }
        return Collections.emptyList();
    }
}
