package cn.lzlnb.litebox.api;

import java.lang.reflect.Constructor;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.List;

/** Framework primitives shared by the native settings and the local engine. */
public interface HookBridge extends AutoCloseable {
    ShellRuntime.HookHandle hook(Member member, ShellRuntime.HookCallback before, ShellRuntime.HookCallback after) throws Throwable;
    Object invokeOriginal(Member member, Object receiver, Object[] arguments) throws Throwable;
    boolean deoptimize(Member member) throws Throwable;
    void callbackFailure(Member member, Throwable failure);
    int iconId();
    Constructor<?> defineMenu(ClassLoader loader, String name, Class<?> base, Class<?> message,
                              List<Method> labels, List<Method> ids, Method click) throws Exception;
    void log(String message);
    void close();
}
