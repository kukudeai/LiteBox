package bsh;

import bsh.util.ValueReferenceMap;

/** API 28-compatible cache. Weak keys AND values avoid retaining script loaders
 * through a cached Method or Class which references its own declaring loader. */
abstract class AndroidClassValue<T> {
    private final ValueReferenceMap<Class<?>,T> values =
        new ValueReferenceMap<>(this::computeValue, ValueReferenceMap.Type.Weak);
    protected abstract T computeValue(Class<?> type);
    final T get(Class<?> type) { return values.get(type); }
}
