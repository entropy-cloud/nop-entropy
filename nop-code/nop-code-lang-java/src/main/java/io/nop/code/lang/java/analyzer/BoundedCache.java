package io.nop.code.lang.java.analyzer;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import com.github.javaparser.resolution.cache.Cache;
import com.github.javaparser.resolution.cache.CacheStats;

/** 有界 LRU 缓存（synchronized + accessOrder LinkedHashMap 淘汰），替代 javaparser 默认的无界非线程安全缓存。包私有：仅 JavaFileAnalyzer 使用。 */
final class BoundedCache<K, V> implements Cache<K, V> {

    private final Map<K, V> map;

    BoundedCache(int maxSize) {
        if (maxSize <= 0) {
            throw new IllegalArgumentException("maxSize must be positive: " + maxSize);
        }
        this.map = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > maxSize;
            }
        };
    }

    @Override
    public synchronized void put(K key, V value) {
        if (key == null || value == null) return;
        map.put(key, value);
    }

    @Override
    public synchronized Optional<V> get(K key) {
        return Optional.ofNullable(map.get(key));
    }

    @Override
    public synchronized void remove(K key) {
        map.remove(key);
    }

    @Override
    public synchronized void removeAll() {
        map.clear();
    }

    @Override
    public synchronized boolean contains(K key) {
        return map.containsKey(key);
    }

    @Override
    public synchronized long size() {
        return map.size();
    }

    @Override
    public synchronized boolean isEmpty() {
        return map.isEmpty();
    }

    @Override
    public synchronized CacheStats stats() {
        return new com.github.javaparser.symbolsolver.cache.DefaultCacheStats();
    }
}
