package cn.lzlnb.litebox.shell;

import java.lang.reflect.Member;
import java.lang.reflect.Method;

/** Only fixed framework symbols used before an Application or an engine loader exists. */
final class BootstrapHooks {
    private final ClassLoader loader;
    BootstrapHooks(ClassLoader loader) { this.loader=loader; }
    Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name,false,loader);
    }
    Object getStatic(Class<?> owner,String name) throws ReflectiveOperationException {
        var field=owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }
    Method method(Class<?> owner,String name,Class<?> result,Class<?>... parameters) throws NoSuchMethodException {
        Method method=owner.getDeclaredMethod(name,parameters);
        if(method.getReturnType()!=result)throw new NoSuchMethodException(name);
        method.setAccessible(true);
        return method;
    }
    void deoptimize(Class<?> owner,Member member) throws ReflectiveOperationException {
        method(owner,"deoptimizeMethod",void.class,Member.class).invoke(null,member);
    }
}
