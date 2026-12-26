package cn.lzlnb.litebox.shell;

import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;



import java.lang.ref.WeakReference;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Adds a host-native settings item. No overlay button and no launcher Activity. */
public final class HostSettingsEntry implements Application.ActivityLifecycleCallbacks {
    private static void log(String event) {
        if (BuildConfig.DEBUG) android.util.Log.d("LiteBox", event);
    }
    private final ClassLoader loader;
    private final cn.lzlnb.litebox.api.HostHooks h;
    private final Consumer<Activity> open;
    public record Row(String title,String description,String route) {}
    private java.util.function.Supplier<List<Row>> rows=()->List.of(new Row("LiteBox","模块设置","home"));
    private java.util.function.BiConsumer<Activity,String> navigate;

    public interface GroupsHook {
        Object[] apply(Object[] groups) throws Exception;
    }

    public interface Registrar {
        void register(Method method, GroupsHook hook);
    }

    private final Registrar registrar;
    private final Set<Class<?>> registeredAdapters =
            Collections.newSetFromMap(new IdentityHashMap<>());
    private WeakReference<Activity> current = new WeakReference<>(null);

    public HostSettingsEntry(Application app,ClassLoader loader,Consumer<Activity> open,cn.lzlnb.litebox.api.HostHooks access,Consumer<String> report,
            java.util.function.Supplier<List<Row>> rows,java.util.function.BiConsumer<Activity,String> navigate) {
        this(app,loader,open,access,(method,hook)->registerNative(access,report,method,hook));this.rows=rows;this.navigate=navigate;
    }

    public HostSettingsEntry(
            Application app, ClassLoader loader, Consumer<Activity> open, cn.lzlnb.litebox.api.HostHooks access, Registrar registrar) {
        this.loader = loader;
        this.h=access;
        this.open = open;
        this.registrar = registrar;
        install(loader);
        app.registerActivityLifecycleCallbacks(this);
    }

    private static void registerNative(cn.lzlnb.litebox.api.HostHooks access,Consumer<String> report,Method method,GroupsHook hook) {
        access.begin();
        try{access.hook(method,call->{
            try {Object[] next=hook.apply((Object[])call.arguments()[0]);if(next!=null)call.arguments()[0]=next;}
            catch(Throwable failure){log("entry.settings.inject");report.accept("LiteBox entry: settings injection failed ("+failure.getClass().getSimpleName()+")");}
        },null);access.commit();}catch(Throwable failure){access.rollback();throw new IllegalStateException("Cannot register settings hook",failure);}
    }

    private synchronized void install(ClassLoader candidate) {
        if (candidate == null) return;
        try {
            Class<?> adapter =
                    h.type(
                            "com.tencent.mobileqq.widget.listitem.QUIListItemAdapter",
                            candidate);
            if (registeredAdapters.contains(adapter)) return;
            boolean registered = false;
            for (Class<?> type = adapter;
                    type != null && type != Object.class;
                    type = type.getSuperclass()) {
                for (Method method : h.methods(type)) {
                    Class<?>[] parameters = method.getParameterTypes();
                    if (method.getReturnType() != void.class
                            || parameters.length != 1
                            || !parameters[0].isArray()) continue;
                    Class<?> group = parameters[0].getComponentType();
                    if (!group.getName().equals("com.tencent.mobileqq.widget.listitem.Group"))
                        continue;
                    registrar.register(method, groups -> (Object[]) inject(group, groups));
                    registered = true;
                }
            }
            if (registered) {registeredAdapters.add(adapter);log("entry.settings.hook");}
            else log("entry.settings.signature");
        } catch (Throwable failure) {
            log("entry.settings.install");
        }
    }

    private Object inject(Class<?> group, Object[] groups) throws Exception {
        Activity owner=current.get();
        if(owner==null || owner.isFinishing() || owner.isDestroyed()
                || !isMainSettingsOwner(owner))return null;
        if (groups == null || groups.length == 0) {log("entry.settings.groups");return null;}
        var templates = new ArrayList<Object>();
        boolean settings = false;
        int search=-1,owned=-1;
        List<Row> desired=rows.get();
        for (int groupIndex=0;groupIndex<groups.length;groupIndex++) {
            Object g=groups[groupIndex];
            if (g == null) continue;
            for (Field field : fields(g.getClass())) {
                Object list = h.read(field,g);
                if (!(list instanceof List<?> items)) continue;
                for (Object item : items) {
                    if (item == null) continue;
                    String title = title(item);
                    if (title.equals("LiteBox")) owned=groupIndex;
                    String name=item.getClass().getName();
                    if(search<0 && name.contains("SearchItemConfig"))search=groupIndex;
                    // Match the legacy main-settings anchors, never generic privacy/account labels.
                    if (title.equals("消息通知") || title.equals("通用") || title.equals("关于QQ与帮助")) settings = true;
                    if (name.startsWith("com.tencent.mobileqq.widget.listitem") && !name.contains("$") && !name.endsWith("Group") && !name.contains("Search") && values(item).size() >= 2 && clickField(item.getClass()) != null)
                        templates.add(item);
                }
            }
        }
        if (!settings) {log("entry.settings.anchor");return null;}
        if(owned>=0){
            var titles=new ArrayList<String>();
            for(Field field:fields(groups[owned].getClass()))if(h.read(field,groups[owned]) instanceof List<?> items)
                for(Object item:items)if(item!=null)titles.add(title(item));
            if(titles.equals(desired.stream().map(Row::title).collect(Collectors.toList()))){log("entry.settings.present");return null;}
        }
        for (Object template : templates) {
            Object added;
            try {
                added = createGroup(group, template,desired);
            } catch (ReflectiveOperationException | IllegalArgumentException unsupported) {
                log("entry.settings.template");
                continue;
            }
            if (added == null) continue;
            if(owned>=0){Object[] result=groups.clone();result[owned]=added;log("entry.settings.inserted");return result;}
            Object result = Array.newInstance(group, groups.length + 1);
            int index=search+1;
            System.arraycopy(groups,0,result,0,index);Array.set(result,index,added);
            System.arraycopy(groups,index,result,index+1,groups.length-index);
            log("entry.settings.inserted");return result;
        }
        log("entry.settings.template");
        return null;
    }

    private boolean isMainSettingsOwner(Activity owner) {
        String main="com.tencent.mobileqq.setting.main.MainSettingFragment";
        String type=owner.getClass().getName();
        if(type.equals("com.tencent.mobileqq.activity.QPublicFragmentActivity"))
            return owner.getIntent()!=null && main.equals(owner.getIntent().getStringExtra("public_fragment_class"));
        // QQ's tablet layout adds the settings Fragment to SplashActivity. Check
        // the top active Fragment, so a retained settings page behind another
        // screen cannot authorize injection into that screen's adapter.
        if(!type.equals("com.tencent.mobileqq.activity.SplashActivity"))return false;
        try {
            Object manager=h.invoke(owner,"getSupportFragmentManager");
            if(!(h.invoke(manager,"getFragments") instanceof List<?> fragments))return false;
            for(int i=fragments.size()-1;i>=0;i--) {
                Object fragment=fragments.get(i);
                if(fragment==null || !Boolean.TRUE.equals(h.invoke(fragment,"isAdded"))
                        || Boolean.TRUE.equals(h.invoke(fragment,"isHidden"))
                        || Boolean.TRUE.equals(h.invoke(fragment,"isDetached"))
                        || Boolean.TRUE.equals(h.invoke(fragment,"isRemoving")))continue;
                return main.equals(fragment.getClass().getName());
            }
        } catch(ReflectiveOperationException | IllegalArgumentException unsupported) { return false; }
        return false;
    }

    private Object createGroup(Class<?> group, Object template,List<Row> desired) throws Exception {
        var values = values(template);
        Object left = null, right = null;
        for (Object value : values) {
            if (isRight(value.getClass())) right = value;
            else if (left == null) left = value;
        }
        if (left == null || right == null) return null;
        var created=new ArrayList<Object>();
        for(Row row:desired) {
            Object leftValue=construct(left.getClass(),row.title(),LiteBoxIcon.resourceId());
            if(leftValue==null)leftValue=construct(left.getClass(),row.title());
            Object rightValue=construct(right.getClass(),row.description());
            if(leftValue==null || rightValue==null)return null;
            Object item=construct(template.getClass(),leftValue,rightValue);
            if(item==null)return null;
            h.write(clickField(item.getClass()),item,
                        (View.OnClickListener)
                                view -> {
                                    Context context = view.getContext();
                                    while (context instanceof ContextWrapper wrapper
                                            && !(context instanceof Activity))
                                        context = wrapper.getBaseContext();
                                    Activity activity =
                                            context instanceof Activity
                                                    ? (Activity) context
                                                    : current.get();
                                    if (activity != null && !activity.isFinishing())
                                        { if(navigate==null)open.accept(activity);else navigate.accept(activity,row.route()); }
                                });
            created.add(item);
        }
        if(created.isEmpty())return null;
        Object item=created.get(0);
        for (Constructor<?> ctor : h.constructors(group)) {
            var types = ctor.getParameterTypes();
            if (types.length != 1
                    || !types[0].isArray()
                    || !types[0].getComponentType().isInstance(item)) continue;
            Object items = Array.newInstance(types[0].getComponentType(), created.size());
            for(int i=0;i<created.size();i++)Array.set(items,i,created.get(i));
            Object added = h.create(ctor,items);
            return added;
        }
        return null;
    }

    private List<Field> fields(Class<?> type) { return h.instanceFields(type); }

    private List<Object> values(Object item) throws ReflectiveOperationException {
        var result = new ArrayList<Object>();
        for (Field f : fields(item.getClass()))
            if (h.fieldType(f).getName().startsWith("com.tencent.mobileqq.widget.listitem")
                    && !h.fieldType(f).isArray()) {
                Object value = h.read(f,item);
                if (value != null) result.add(value);
            }
        return result;
    }

    private String title(Object item) throws Exception {
        for (Object value : values(item))
            for (Field field : fields(value.getClass()))
                if (CharSequence.class.isAssignableFrom(h.fieldType(field))) {
                    Object text = h.read(field,value);
                    if (text != null && !text.toString().isEmpty()) return text.toString();
                }
        return "";
    }

    private Field clickField(Class<?> type) {
        for (Field f : fields(type))
            if (View.OnClickListener.class.isAssignableFrom(h.fieldType(f))) return f;
        return null;
    }

    private boolean isRight(Class<?> type)throws NoSuchMethodException {
        for (Constructor<?> ctor : h.constructors(type)) {
            Class<?>[] p = ctor.getParameterTypes();
            if (p.length < 2 || !CharSequence.class.isAssignableFrom(p[0])) continue;
            boolean match = true;
            for (int i = 1; i < p.length; i++)
                if (p[i] != boolean.class && p[i] != Boolean.class) match = false;
            if (match) return true;
        }
        return false;
    }

    private Object construct(Class<?> type, Object... supplied)throws NoSuchMethodException {
        Constructor<?>[] constructors = h.constructors(type).toArray(new Constructor<?>[0]);
        Arrays.sort(constructors, Comparator.comparingInt(Constructor::getParameterCount));
        for (Constructor<?> ctor : constructors) {
            Class<?>[] p = ctor.getParameterTypes();
            Object[] args = new Object[p.length];
            int next = 0;
            boolean valid = true;
            for (int i = 0; i < p.length; i++) {
                if (p[i].getName().contains("DefaultConstructorMarker")) {
                    valid = false;
                    break;
                }
                if (next < supplied.length
                        && (p[i].isInstance(supplied[next])
                                || p[i] == int.class && supplied[next] instanceof Integer))
                    args[i] = supplied[next++];
                else if (p[i] == boolean.class) args[i] = false;
                else if (p[i] == int.class) args[i] = 0;
                else if (!p[i].isPrimitive()) args[i] = null;
                else {
                    valid = false;
                    break;
                }
            }
            if (valid && next == supplied.length)
                try {
                    return h.create(ctor,args);
                } catch (Exception ignored) {
                }
        }
        return null;
    }

    public void onActivityResumed(Activity activity) {
        if(activity.getClass().getName().equals("com.tencent.mobileqq.activity.SplashActivity") || activity.getClass().getName().equals("com.tencent.mobileqq.activity.QPublicFragmentActivity"))log("entry.activity");
        current = new WeakReference<>(activity);
        install(loader);
        install(activity.getClassLoader());
    }

    public void onActivityCreated(Activity a, Bundle state) {
        current = new WeakReference<>(a);
        install(a.getClassLoader());
    }

    public void onActivityStarted(Activity a) {}

    public void onActivityPaused(Activity a) {}

    public void onActivityStopped(Activity a) {}

    public void onActivitySaveInstanceState(Activity a, Bundle state) {}

    public void onActivityDestroyed(Activity a) {
        
        if (current.get() == a) current.clear();
    }
}
