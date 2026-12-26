package cn.lzlnb.litebox.api;

import android.content.Context;

import java.io.File;
import java.lang.reflect.Member;

public interface ShellRuntime {
    Context context();

    String hostPackage();

    String hostVersion();

    File moduleDirectory() throws Exception;

    boolean sessionActive();

    String currentAccount();

    HookAccess hooks();

    interface Scheduler {
        void schedule(long epochMillis, Runnable callback);
        void cancel();
        boolean exact();
    }

    interface Configuration {
        String readSection(String field, String account) throws Exception;
        void writeSection(String field, String account, String expected, String value) throws Exception;
    }

    interface HookHandle {
        void close();
    }

    interface HookCallback {
        void invoke(HookCall call) throws Throwable;
    }

    interface HookCall {
        Member member();

        Object receiver();

        Object[] arguments();

        Object result();

        void result(Object value);

        Throwable error();

        void error(Throwable value);
    }
}
