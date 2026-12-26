package cn.lzlnb.litebox.api;

import java.lang.reflect.*;
import java.util.List;

/** Stable module-owned ABI. Framework and locator types must never cross this boundary. */
public interface HookAccess {
    interface ProxyCallback { Object invoke(String method, Object[] arguments) throws Throwable; }
    Object proxy(Class<?> type,ProxyCallback callback);
    Object scriptMenuItem(Object template,Object message,String label,Runnable action)throws Throwable;
    Object scriptMenuItem(Object template,Object message,String label,int id,Runnable action)throws Throwable;
    boolean isScriptMenuItem(Object value);
    /** Prepare the host adapter during background discovery, before a user opens a menu. */
    default void prepareScriptMenu() throws Throwable {}
    Object copy(Object value)throws ReflectiveOperationException;
    Field semanticField(Object value,String name)throws ReflectiveOperationException;
    List<Field> fieldsOfType(Class<?> owner,Class<?> type);
    String describe(Object value);
    Class<?> fieldType(Field field);
    Class<?> type(String name) throws ClassNotFoundException;
    /** Declared non-bridge, non-synthetic methods; an empty name selects all for signature filtering. */
    List<Method> named(Class<?> type,String name) throws NoSuchMethodException;
    Method method(Class<?> type,String name,Class<?> returns,Class<?>... parameters) throws NoSuchMethodException;
    Method unique(List<Method> candidates) throws NoSuchMethodException;
    Method strings(String scope,String... texts) throws Throwable;
    /** An empty scope searches all host packages, including obfuscated root packages. */
    List<Method> findStrings(String scope,String... texts) throws Throwable;
    Method signature(String scope,Class<?> returns,Class<?>... parameters) throws Throwable;
    List<Method> findSignature(String scope,Class<?> returns,Class<?>... parameters) throws Throwable;
    int modifiers(Member member);
    Constructor<?> constructor(Class<?> type,Class<?>... parameters) throws NoSuchMethodException;
    List<Constructor<?>> constructors(Class<?> type) throws NoSuchMethodException;
    Class<?>[] parameters(Executable member);
    Class<?> returns(Method method);
    Class<?> owner(Member member);
    Field field(Class<?> type,String name) throws NoSuchFieldException;
    Field fieldOfType(Class<?> owner,Class<?> type) throws NoSuchFieldException;
    Field staticField(Class<?> type,Class<?> fieldType) throws NoSuchFieldException;
    Object get(Object receiver,String name) throws ReflectiveOperationException;
    Object getStatic(Class<?> type,String name) throws ReflectiveOperationException;
    void set(Object receiver,String name,Object value) throws ReflectiveOperationException;
    Object read(Field field,Object receiver) throws ReflectiveOperationException;
    void write(Field field,Object receiver,Object value) throws ReflectiveOperationException;
    /** Restore only this scope's value; a later writer keeps ownership of its replacement. */
    default ShellRuntime.HookHandle overrideStatic(Class<?> owner,String name,Object value) throws ReflectiveOperationException {
        throw new UnsupportedOperationException("Scoped field replacement unavailable");
    }
    void requireFields(Class<?> type,String... names) throws NoSuchFieldException;
    Object invoke(Object receiver,String name,Object... arguments) throws ReflectiveOperationException;
    Object call(Method method,Object receiver,Object... arguments) throws ReflectiveOperationException;
    Object create(Constructor<?> constructor,Object... arguments) throws ReflectiveOperationException;
    Object invokeOriginal(Member member,Object receiver,Object[] arguments) throws Throwable;
    ShellRuntime.HookHandle hook(Member member,ShellRuntime.HookCallback before,ShellRuntime.HookCallback after) throws Throwable;
    default boolean deoptimize(Member member) throws Throwable { return false; }
    void constructors(Class<?> type,ShellRuntime.HookCallback after) throws Throwable;
    void begin();
    void commit();
    void rollback();
    void finishDiscovery();
    default List<Method> invoking(String scope,Method target) throws Throwable { throw new UnsupportedOperationException(); }
    default List<Method> invoked(String scope,Method target) throws Throwable { throw new UnsupportedOperationException(); }
    default String methodDescription(Method method) { return method.toGenericString(); }
}
