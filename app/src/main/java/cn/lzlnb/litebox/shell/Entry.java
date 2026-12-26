package cn.lzlnb.litebox.shell;

import cn.lzlnb.litebox.engine.CommunityCatalog;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class Entry implements IXposedHookLoadPackage {
    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam target) throws Throwable {
        if (!target.isFirstApplication || !target.packageName.equals(target.processName)) return;
        if (!CommunityCatalog.QQ.equals(target.packageName) &&
            !CommunityCatalog.TIM.equals(target.packageName) &&
            !"com.miui.screenrecorder".equals(target.packageName)) return;

        ClassicHookBackend.afterApplicationAttach(application ->
            CommunityBootstrap.start(application, target.classLoader, new ClassicHookBackend()));
    }
}
