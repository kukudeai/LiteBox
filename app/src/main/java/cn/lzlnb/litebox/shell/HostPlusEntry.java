package cn.lzlnb.litebox.shell;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.drawable.Drawable;
import android.view.View;
import cn.lzlnb.litebox.api.HookAccess;
import java.util.ArrayList;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** QQ home-page menu entry. */
public final class HostPlusEntry {
    public static final int ENTRY_ID = 199299;
    private final HookAccess h;
    private final Consumer<Activity> open;
    private final Consumer<String> report;

    public HostPlusEntry(HookAccess access, Consumer<Activity> open) { this(access,open,ignored->{}); }
    public HostPlusEntry(HookAccess access, Consumer<Activity> open, Consumer<String> report) { this.h=access;this.open=open;this.report=report; }

    public void install() {
        h.begin();
        try {
            Class<?> type=h.type("com.tencent.widget.PopupMenuDialog");
            // Inject before QQ sizes the popup. Its rendering helper has two overloads.
            var builders=h.named(type,"conversationPlusBuild").stream().filter(m->{
                var p=h.parameters(m);return h.returns(m)==type && p.length>=2 && p[0]==Activity.class && java.util.List.class.isAssignableFrom(p[1]);
            }).collect(Collectors.toList());
            if(builders.isEmpty())throw new NoSuchMethodException("Home plus builder unavailable");
            var click=h.method(type,"onClick",void.class,View.class);
            for(var build:builders)h.hook(build,call->{
                try {
                    Object next=inject(call.arguments()[1]);
                    if(next!=null){call.arguments()[1]=next;if(BuildConfig.DEBUG) report.accept("entry.plus.inserted");}
                    else if(BuildConfig.DEBUG) report.accept("entry.plus.template");
                } catch(ReflectiveOperationException | IllegalArgumentException failed) { if(BuildConfig.DEBUG) report.accept("entry.plus.inject");report.accept("LiteBox entry: home plus injection failed ("+failed.getClass().getSimpleName()+")"); }
            },null);
            h.hook(click,call->{
                View view=(View)call.arguments()[0];if(view==null || view.getId()!=ENTRY_ID)return;
                Activity activity=activity(view.getContext());if(activity==null || activity.isFinishing() || activity.isDestroyed())return;
                // Consume our ID so QQ never dispatches it as an official item.
                call.result(null);
                try { h.invoke(call.receiver(),"dismiss"); } catch(ReflectiveOperationException ignored) {}
                try { open.accept(activity); } catch(Throwable failed) {
                    if(BuildConfig.DEBUG) report.accept("entry.plus.open");
                    try { cn.lzlnb.litebox.api.ModuleUi.notice(activity,"模块入口打开失败（"+failed.getClass().getSimpleName()+"），请完整重启 QQ。", 1); } catch(Throwable ignored) {}
                }
            },null);
            h.commit();
            report.accept("LiteBox entry: home plus ready");
            if(BuildConfig.DEBUG) report.accept("entry.plus.hook");
        } catch(Throwable unsupported) { if(BuildConfig.DEBUG) report.accept("entry.plus.install");h.rollback();report.accept("LiteBox entry: home plus registration failed ("+unsupported.getClass().getSimpleName()+")"); }
    }

    public Object inject(Object original) throws ReflectiveOperationException {
        if(!(original instanceof java.util.List<?> items) || items.isEmpty())return null;
        for(Object template:items)if(template!=null) {
            try {
                Object added=h.create(h.constructor(template.getClass(),int.class,String.class,String.class,int.class),ENTRY_ID,"LiteBox","模块设置",3);
                // Probe only a detached model: do not assume an unobfuscated ID field or toString().
                var ids=h.fieldsOfType(template.getClass(),int.class).stream().filter(f->{
                    try { return ((Number)h.read(f,added)).intValue()==ENTRY_ID; } catch(ReflectiveOperationException e) { return false; }
                }).collect(Collectors.toList());
                if(ids.size()!=1)continue;
                for(Object item:items)if(template.getClass().isInstance(item) && ((Number)h.read(ids.get(0),item)).intValue()==ENTRY_ID)return null;
                // A detached drawable avoids sharing the host's resource package IDs.
                var icon=h.field(template.getClass(),"drawable");
                if(h.fieldType(icon)!=Drawable.class)continue;
                // The host inflates each row from this detached model.
                Drawable drawable=new LiteBoxIcon();
                h.write(icon,added,drawable);
                var result=new ArrayList<Object>(items.size()+1);result.add(added);result.addAll(items);return result;
            } catch(NoSuchMethodException | NoSuchFieldException unsupported) { /* Try another host template. */ }
        }
        return null;
    }

    private static Activity activity(Context context) {
        for(int depth=0;depth<16 && context!=null;depth++) {
            if(context instanceof Activity)return (Activity)context;
            if(!(context instanceof ContextWrapper))return null;
            Context next=((ContextWrapper)context).getBaseContext();if(next==context)return null;context=next;
        }
        return null;
    }
}
