package cn.lzlnb.litebox.shell;

import android.app.Application;
import android.content.Context;
import cn.lzlnb.litebox.api.ShellRuntime;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Member;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** The only implementation that calls the classic Xposed API. Each instance owns one scope. */
final class ClassicHookBackend implements HookBackend {
    private final List<ShellRuntime.HookHandle> handles=new ArrayList<>();
    private volatile boolean active=true;
    public synchronized int hookCount(){return handles.size();}
    public void log(String message){XposedBridge.log(message);}
    static void afterApplicationAttach(Consumer<Application> attached)throws Throwable {
        var method=Application.class.getDeclaredMethod("attach",Context.class);method.setAccessible(true);
        new ClassicHookBackend().hook(method,null,call->attached.accept((Application)call.receiver()));
    }
    public synchronized ShellRuntime.HookHandle hook(Member member,ShellRuntime.HookCallback before,ShellRuntime.HookCallback after) {
        if(!active)throw new SecurityException("Framework scope is closed");
        var original=XposedBridge.hookMethod(member,new XC_MethodHook(){
            protected void beforeHookedMethod(MethodHookParam parameter)throws Throwable {if(active && before!=null)before.invoke(wrap(parameter));}
            protected void afterHookedMethod(MethodHookParam parameter)throws Throwable {if(active && after!=null)after.invoke(wrap(parameter));}
        });
        ShellRuntime.HookHandle[] reference=new ShellRuntime.HookHandle[1];
        ShellRuntime.HookHandle handle=()->{synchronized(ClassicHookBackend.this){if(handles.remove(reference[0]))original.unhook();}};
        reference[0]=handle;handles.add(handle);return handle;
    }
    public Object invokeOriginal(Member member,Object receiver,Object[] arguments)throws Throwable {
        if(!active)throw new SecurityException("Framework scope is closed");
        return XposedBridge.invokeOriginalMethod(member,receiver,arguments);
    }
    public boolean deoptimize(Member member)throws Throwable {
        if(!active)throw new SecurityException("Framework scope is closed");
        var access=new BootstrapHooks(XposedBridge.class.getClassLoader());
        try {
            access.deoptimize(XposedBridge.class,member);
            return true;
        }catch(NoSuchMethodException unavailable){return false;}
    }
    public synchronized void close(){active=false;for(var handle:new ArrayList<>(handles))try{handle.close();}catch(Throwable ignored){}handles.clear();}
    private static ShellRuntime.HookCall wrap(XC_MethodHook.MethodHookParam parameter){
        return new ShellRuntime.HookCall(){
            public Member member(){return parameter.method;}
            public Object receiver(){return parameter.thisObject;}
            public Object[] arguments(){return parameter.args;}
            public Object result(){return parameter.getResult();}
            public void result(Object value){parameter.setResult(value);}
            public Throwable error(){return parameter.getThrowable();}
            public void error(Throwable value){parameter.setThrowable(value);}
        };
    }
}
