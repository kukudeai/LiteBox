package cn.lzlnb.litebox.api;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/** Session used by bootstrap adapters. Scoped feature code receives only guarded HookAccess. */
public interface HostHooks extends HookAccess, AutoCloseable {
    Class<?> type(String name, ClassLoader candidate) throws ClassNotFoundException;
    List<Method> methods(Class<?> type);
    List<Field> instanceFields(Class<?> type);
    List<Class<?>> typesWithField(Class<?> type) throws Throwable;
    List<Field> usedFields(Method method, boolean writes) throws Throwable;
    void close();
}
