package com.arlenet.sqlparser.metadata;

import com.arlenet.sqlparser.api.MetadataProvider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 线程安全的元数据缓存装饰器（支持 LRU 容量淘汰、TTL 过期与空结果负缓存）
 */
public class CachingMetadataProvider implements MetadataProvider {

    public static final int DEFAULT_MAX_SIZE = 1000;
    public static final long DEFAULT_TTL_MILLIS = 5 * 60 * 1000L;

    private final MetadataProvider delegate;
    private final long ttlMillis;
    private final int maxSize;
    private final boolean cacheEmptyResult;
    private final boolean caseSensitive;
    private final Object lock = new Object();
    private final Map<CacheKey, CacheEntry> cache;

    public CachingMetadataProvider(MetadataProvider delegate) {
        this(delegate, DEFAULT_TTL_MILLIS, DEFAULT_MAX_SIZE, true, false);
    }

    public CachingMetadataProvider(
            MetadataProvider delegate,
            long ttlMillis,
            int maxSize,
            boolean cacheEmptyResult,
            boolean caseSensitive) {
        this.delegate = Objects.requireNonNull(delegate, "delegate MetadataProvider must not be null");
        this.ttlMillis = ttlMillis;
        this.maxSize = Math.max(1, maxSize);
        this.cacheEmptyResult = cacheEmptyResult;
        this.caseSensitive = caseSensitive;
        final int cap = this.maxSize;
        this.cache = new LinkedHashMap<CacheKey, CacheEntry>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<CacheKey, CacheEntry> eldest) {
                return size() > cap;
            }
        };
    }

    public MetadataProvider getDelegate() {
        return delegate;
    }

    @Override
    public List<String> getTableColumns(String catalog, String database, String table) {
        if (table == null || table.trim().isEmpty()) {
            return Collections.emptyList();
        }
        CacheKey key = buildKey(catalog, database, table);
        long now = System.currentTimeMillis();

        synchronized (lock) {
            CacheEntry hit = cache.get(key);
            if (hit != null) {
                if (ttlMillis <= 0 || now < hit.expireAt) {
                    return hit.columns;
                }
                cache.remove(key);
            }
        }

        // 在同步块外执行底层查询（避免慢 JDBC 查询阻塞其他表的缓存读取），若抛出异常则不写入缓存
        List<String> loaded = delegate.getTableColumns(catalog, database, table);
        List<String> normalizedResult = (loaded == null || loaded.isEmpty())
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(loaded));

        if (!normalizedResult.isEmpty() || cacheEmptyResult) {
            long expireAt = ttlMillis > 0 ? (System.currentTimeMillis() + ttlMillis) : Long.MAX_VALUE;
            synchronized (lock) {
                cache.put(key, new CacheEntry(normalizedResult, expireAt));
            }
        }
        return normalizedResult;
    }

    /**
     * 失效指定表的缓存条目
     */
    public void invalidate(String catalog, String database, String table) {
        CacheKey key = buildKey(catalog, database, table);
        synchronized (lock) {
            cache.remove(key);
        }
    }

    /**
     * 清空全部缓存
     */
    public void clearCache() {
        synchronized (lock) {
            cache.clear();
        }
    }

    public int size() {
        synchronized (lock) {
            return cache.size();
        }
    }

    private CacheKey buildKey(String catalog, String database, String table) {
        return new CacheKey(
                normalizePart(catalog),
                normalizePart(database),
                normalizePart(table));
    }

    private String normalizePart(String val) {
        String cleaned = InMemoryMetadataProvider.cleanIdentifier(val);
        if (cleaned == null) {
            return null;
        }
        return caseSensitive ? cleaned : cleaned.toLowerCase(Locale.ROOT);
    }

    private static final class CacheEntry {
        final List<String> columns;
        final long expireAt;

        CacheEntry(List<String> columns, long expireAt) {
            this.columns = columns;
            this.expireAt = expireAt;
        }
    }

    private static final class CacheKey {
        final String catalog;
        final String database;
        final String table;

        CacheKey(String catalog, String database, String table) {
            this.catalog = catalog;
            this.database = database;
            this.table = table;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof CacheKey)) return false;
            CacheKey cacheKey = (CacheKey) o;
            return Objects.equals(catalog, cacheKey.catalog)
                    && Objects.equals(database, cacheKey.database)
                    && Objects.equals(table, cacheKey.table);
        }

        @Override
        public int hashCode() {
            return Objects.hash(catalog, database, table);
        }
    }
}
