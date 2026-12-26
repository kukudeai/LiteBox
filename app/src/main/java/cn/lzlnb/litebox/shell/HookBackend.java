package cn.lzlnb.litebox.shell;

import cn.lzlnb.litebox.api.ShellRuntime;
import java.lang.reflect.Member;

/** A scope owns all of its callback handles. */
public interface HookBackend extends cn.lzlnb.litebox.api.HookBridge {
    ShellRuntime.HookHandle hook(Member member,ShellRuntime.HookCallback before,ShellRuntime.HookCallback after) throws Throwable;
    Object invokeOriginal(Member member,Object receiver,Object[] arguments) throws Throwable;
    default boolean deoptimize(Member member) throws Throwable { return false; }
    default int hookCount(){return 0;}
    default void log(String message){}
    default void callbackFailure(Member member,Throwable failure) {
        log("LiteBox callback: " + failure.getClass().getSimpleName());
    }
    default int iconId() { return LiteBoxIcon.resourceId(); }
    default java.lang.reflect.Constructor<?> defineMenu(ClassLoader loader,String name,Class<?> base,Class<?> message,
            java.util.List<java.lang.reflect.Method> labels,java.util.List<java.lang.reflect.Method> ids,
            java.lang.reflect.Method click) throws Exception {
        return MenuClassWriter.define(loader,name,base,message,labels,ids,click);
    }
    void close();
}
