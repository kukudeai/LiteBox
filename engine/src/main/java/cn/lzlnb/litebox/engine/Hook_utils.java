package cn.lzlnb.litebox.engine;

import cn.lzlnb.litebox.api.ShellRuntime;
import cn.lzlnb.litebox.api.HostHooks;
import cn.lzlnb.litebox.api.HookBridge;
import java.util.function.BooleanSupplier;

import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/** Engine-owned reflection, host matching and hook transactions. All caches belong to one session. */
public final class Hook_utils implements HostHooks {
    public interface Locator {
        List<Method> find(String scope,String[] strings)throws Throwable;
        default List<Method> signature(String scope,Class<?> returns,Class<?>[] parameters)throws Throwable { throw new UnsupportedOperationException(); }
        default List<Method> invoking(String scope,Method target)throws Throwable { throw new UnsupportedOperationException(); }
        default List<Method> invoked(String scope,Method target)throws Throwable { throw new UnsupportedOperationException(); }
        default List<Class<?>> typesWithField(Class<?> type)throws Throwable { throw new UnsupportedOperationException(); }
        default List<Field> usedFields(Method method,boolean writes)throws Throwable { throw new UnsupportedOperationException(); }
        void close();
    }
    private final ClassLoader loader;
    private final HookBridge backend;
    private final Locator locator;
    private final BooleanSupplier active;
    private final android.content.res.Resources menuResources;
    private final Map<String, Class<?>> classes = new ConcurrentHashMap<>();
    private record FieldKey(Class<?> owner,String name,boolean semantic) {}
    private final Map<FieldKey, Field> fields = new ConcurrentHashMap<>();
    private final Map<Class<?>,List<Field>> instanceFields=new ConcurrentHashMap<>();
    private final Map<Class<?>,Map<Class<?>,List<Field>>> typedFields=new ConcurrentHashMap<>();
    private final Map<Class<?>,List<Method>> declaredMethods=new ConcurrentHashMap<>();
    private record Invocation(String name,List<Class<?>> arguments) {}
    private final Map<Class<?>,Map<Invocation,Method>> invocations=new ConcurrentHashMap<>();
    private final Map<ClassLoader,Map<String,Class<?>>> alternateClasses=new ConcurrentHashMap<>();
    public Class<?> type(String name,ClassLoader candidate)throws ClassNotFoundException {
        check();if(candidate==loader)return type(name);
        var cache=alternateClasses.computeIfAbsent(candidate,key->new ConcurrentHashMap<>());
        Class<?> value=cache.get(name);if(value==null){value=Class.forName(name,false,candidate);cache.put(name,value);}return value;
    }
    public List<Method> methods(Class<?> type) { check();return declaredMethods.computeIfAbsent(type,c->{var all=c.getDeclaredMethods();for(var m:all)m.setAccessible(true);return List.of(all);}); }
    public List<Field> instanceFields(Class<?> type) {
        check();return instanceFields.computeIfAbsent(type,key->{var result=new ArrayList<Field>();for(Class<?> c=key;c!=null&&c!=Object.class;c=c.getSuperclass())for(var f:c.getDeclaredFields())if(!Modifier.isStatic(f.getModifiers())){f.setAccessible(true);result.add(f);}return List.copyOf(result);});
    }
    private static final class MenuAdapter {
        final Constructor<?> constructor;
        final List<Method> ids;
        int iconIndex;
        MenuAdapter(Constructor<?> constructor,List<Method> ids,int iconIndex){this.constructor=constructor;this.ids=ids;this.iconIndex=iconIndex;}
    }
    private final Map<Class<?>,MenuAdapter> scriptMenuTypes=new ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicLong menuSequence=new java.util.concurrent.atomic.AtomicLong();
    private final ThreadLocal<List<ShellRuntime.HookHandle>> pending=ThreadLocal.withInitial(ArrayList::new);

    public Hook_utils(ClassLoader loader,HookBridge backend,Locator locator,BooleanSupplier active) {
        this(loader,backend,locator,active,android.content.res.Resources.getSystem());
    }
    public Hook_utils(ClassLoader loader,HookBridge backend,Locator locator,BooleanSupplier active,android.content.res.Resources menuResources) {
        this.loader=loader;this.backend=backend;this.locator=locator;this.active=active;this.menuResources=Objects.requireNonNull(menuResources);
    }
    private void check(){if(!active.getAsBoolean())throw new SecurityException("Hook session is closed");}
    public Object proxy(Class<?> type,ProxyCallback callback) {
        check();if(!type.isInterface())throw new IllegalArgumentException("Proxy requires an interface");
        return Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(proxy,method,args)->{
            if(method.getDeclaringClass()==Object.class) {
                if(method.getName().equals("hashCode"))return System.identityHashCode(proxy);
                if(method.getName().equals("equals"))return proxy==args[0];
                return "LiteBox callback";
            }
            Object result=active.getAsBoolean()?callback.invoke(method.getName(),args==null?new Object[0]:args):null;
            if(result!=null || !method.getReturnType().isPrimitive() || method.getReturnType()==void.class)return result;
            Class<?> returns=method.getReturnType();if(returns==boolean.class)return false;if(returns==char.class)return '\0';if(returns==byte.class)return (byte)0;if(returns==short.class)return (short)0;if(returns==long.class)return 0L;if(returns==float.class)return 0F;if(returns==double.class)return 0D;return 0;
        });
    }
    public synchronized Object scriptMenuItem(Object template,Object message,String label,Runnable action)throws Throwable {
        return scriptMenuItem(template,message,label,66778,action);
    }
    public boolean isScriptMenuItem(Object value) {
        check();if(value==null)return false;
        MenuAdapter generated=scriptMenuTypes.get(value.getClass().getSuperclass());
        return generated!=null && generated.constructor.getDeclaringClass()==value.getClass();
    }
    public synchronized void prepareScriptMenu()throws Throwable {
        check();if(locator==null)return;
        Class<?> msg=type("com.tencent.mobileqq.aio.msg.AIOMsgItem");
        for(Class<?> candidate:locator.typesWithField(msg)) {
            if(!Modifier.isAbstract(candidate.getModifiers()))continue;
            try{candidate.getDeclaredConstructor(msg);}catch(NoSuchMethodException ignored){continue;}
            try{menuAdapter(candidate,msg);}catch(NoSuchMethodException ignored){}
        }
    }
    public synchronized Object scriptMenuItem(Object template,Object message,String label,int id,Runnable action)throws Throwable {
        check();Class<?> msg=type("com.tencent.mobileqq.aio.msg.AIOMsgItem");Class<?> base=template.getClass().getSuperclass();
        while(base!=null) {try{base.getDeclaredConstructor(msg);break;}catch(NoSuchMethodException missing){base=base.getSuperclass();}}
        if(base==null)throw new NoSuchMethodException("Message menu base constructor unavailable");
        MenuAdapter generated=menuAdapter(base,msg);
        if(generated.iconIndex<0) {
            int iconIndex=-1;
            // Resolve the icon from a real host item once, without constructing
            // any host items while preparing the adapter on the worker.
            for(int index=0;index<generated.ids.size();index++) {
                Method method=generated.ids.get(index);method.setAccessible(true);
                int value=(Integer)method.invoke(template);String resourceType;
                try{resourceType=menuResources.getResourceTypeName(value);}catch(android.content.res.Resources.NotFoundException missing){continue;}
                if(resourceType.equals("drawable")||resourceType.equals("mipmap")){if(iconIndex>=0)throw new NoSuchMethodException("Ambiguous menu icon method");iconIndex=index;}
            }
            if(iconIndex<0)throw new NoSuchMethodException("Message menu icon not identified");
            generated.iconIndex=iconIndex;
        }
        int icon=backend.iconId();
        return generated.constructor.newInstance(message,label,generated.iconIndex==0?icon:id,generated.iconIndex==1?icon:id,(Runnable)()->{check();action.run();});
    }
    private MenuAdapter menuAdapter(Class<?> base,Class<?> msg)throws Exception {
        MenuAdapter generated=scriptMenuTypes.get(base);
        if(generated==null) {
            // Keep generated adapters in their owning module's namespace, also
            // after R8 renames this class. A default-package DEX loses ownership.
            String name=Hook_utils.class.getName()+"$ScriptMenu"+menuSequence.incrementAndGet();
            List<Method> ints=new ArrayList<>(),strings=new ArrayList<>(),clicks=new ArrayList<>();
            for(Method method:base.getDeclaredMethods())if(!Modifier.isStatic(method.getModifiers())&&!Modifier.isFinal(method.getModifiers())&&method.getParameterCount()==0) {
                if(method.getReturnType()==int.class)ints.add(method);
                else if(method.getReturnType()==String.class&&Modifier.isAbstract(method.getModifiers()))strings.add(method);
                // QQ 9.5.0 also has a concrete no-arg callback on menu display. Inherit it.
                else if(method.getReturnType()==void.class&&Modifier.isAbstract(method.getModifiers()))clicks.add(method);
            }
            if(ints.size()!=2||strings.isEmpty()||clicks.size()!=1)throw new NoSuchMethodException("Message menu shape changed");
            // This is a small Java adapter, not a user script. Emit direct bytecode:
            // parsing/evaluating a BeanShell class here blocked the first long press,
            // and its generated constructors kept evaluating script code on later opens.
            long started=android.os.SystemClock.uptimeMillis();
            int iconIndex=-1;
            // QQ binds b() to ImageView and c() to View.setId. The base is renamed
            // between host versions (for example 9.2.90 uses f, newer hosts use e).
            // Keep the checked menu shape, without requiring a resolvable official icon.
            if(base.getPackage() != null && base.getPackage().getName().equals("com.tencent.qqnt.aio.menu.ui")) {
                String first=ints.get(0).getName(),second=ints.get(1).getName();
                if(first.equals("b") && second.equals("c"))iconIndex=0;
                if(first.equals("c") && second.equals("b"))iconIndex=1;
            }
            generated=new MenuAdapter(backend.defineMenu(loader,name,base,msg,strings,ints,clicks.get(0)),List.copyOf(ints),iconIndex);
            check();
            scriptMenuTypes.put(base,generated);
            if(backend!=null)backend.log("LiteBox message menu adapter ready in "+(android.os.SystemClock.uptimeMillis()-started)+" ms");
        }
        return generated;
    }
    public Object copy(Object value)throws ReflectiveOperationException {
        check();Object result=create(constructor(value.getClass()));
        for(Class<?> c=value.getClass();c!=null;c=c.getSuperclass())for(Field field:c.getDeclaredFields())if(!Modifier.isStatic(field.getModifiers())) {field.setAccessible(true);field.set(result,field.get(value));}
        return result;
    }
    public String describe(Object value) {
        check();try{return describeValue(value,new IdentityHashMap<>(),0,new int[]{4096}).toString();}catch(Exception e){throw new IllegalStateException("Message serialization failed",e);}
    }
    public Class<?> fieldType(Field field) { check();return field.getType(); }
    private Object describeValue(Object value,IdentityHashMap<Object,Boolean> seen,int depth,int[] budget)throws Exception {
        if(value==null)return org.json.JSONObject.NULL;if(--budget[0]<0)return "[limit]";
        if(value instanceof CharSequence)return value.toString().substring(0,Math.min(value.toString().length(),32768));
        if(value instanceof Number || value instanceof Boolean)return value;
        if(depth>=7 || seen.put(value,true)!=null)return "[nested]";
        try {
            if(value instanceof Iterable<?> || value.getClass().isArray()) {var array=new org.json.JSONArray();int size=value.getClass().isArray()?Array.getLength(value):0;if(value instanceof Iterable<?> values){for(Object item:values){if(array.length()>=256)break;array.put(describeValue(item,seen,depth+1,budget));}}else for(int i=0;i<Math.min(size,256);i++)array.put(describeValue(Array.get(value,i),seen,depth+1,budget));return array;}
            var result=new org.json.JSONObject();
            for(Class<?> c=value.getClass();c!=null && c!=Object.class;c=c.getSuperclass())for(Field f:c.getDeclaredFields())if(!Modifier.isStatic(f.getModifiers())&&!f.isSynthetic()) {
                if(result.length()>=128)break;String name=f.getName();if(name.matches("(?i).*(authkey|cookie|token|password|skey).*|mm")){result.put(name,"[hidden]");continue;}
                try{f.setAccessible(true);result.put(name,describeValue(f.get(value),seen,depth+1,budget));}catch(ReflectiveOperationException|RuntimeException ignored){result.put(name,"[unavailable]");}
            }
            return result;
        } finally {seen.remove(value);}
    }
    public List<Field> fieldsOfType(Class<?> owner,Class<?> type) {
        check();return typedFields.computeIfAbsent(owner,key->new ConcurrentHashMap<>()).computeIfAbsent(type,key->instanceFields(owner).stream().filter(f->f.getType()==key).collect(Collectors.collectingAndThen(Collectors.toList(), Collections::unmodifiableList)));
    }
    public Field semanticField(Object value,String name)throws ReflectiveOperationException {
        check();try{return field(value.getClass(),name);}catch(NoSuchFieldException ignored){}
        var key=new FieldKey(value.getClass(),name,true);Field cached=fields.get(key);if(cached!=null)return cached;
        // Probe a detached copy: QQ quotes text and often repeats it in contentDescription.
        var pattern=java.util.regex.Pattern.compile("(?:^|[,{(]\\s*)"+java.util.regex.Pattern.quote(name)+"=(?:'([^']*)'|\"([^\"]*)\"|([^,})]*))");
        Object probe=copy(value);List<Field> matches=new ArrayList<>();
        for(Class<?> c=value.getClass();c!=null;c=c.getSuperclass())for(Field f:c.getDeclaredFields())if(!Modifier.isStatic(f.getModifiers()) && (f.getType()==String.class || f.getType()==int.class)) {
            f.setAccessible(true);Object previous=f.get(probe);Object marker=f.getType()==String.class?"LiteBoxFieldProbe":Integer.MIN_VALUE+66778;
            try { f.set(probe,marker);var matcher=pattern.matcher(probe.toString());if(matcher.find() && String.valueOf(marker).equals(matcher.group(1)!=null?matcher.group(1):matcher.group(2)!=null?matcher.group(2):matcher.group(3)))matches.add(f); }
            finally { f.set(probe,previous); }
        }
        if(matches.size()!=1)throw new NoSuchFieldException("Ambiguous semantic field: "+name);fields.put(key,matches.get(0));return matches.get(0);
    }
    public Class<?>[] parameters(Executable member){check();return member.getParameterTypes();}
    public Class<?> returns(Method method){check();return method.getReturnType();}
    public Class<?> owner(Member member){check();return member.getDeclaringClass();}
    public int modifiers(Member member){check();return member.getModifiers();}
    public Constructor<?> constructor(Class<?> type,Class<?>... parameters)throws NoSuchMethodException {check();var found=type.getDeclaredConstructor(parameters);found.setAccessible(true);return found;}
    public List<Constructor<?>> constructors(Class<?> type)throws NoSuchMethodException {check();var all=type.getDeclaredConstructors();if(all.length==0)throw new NoSuchMethodException(type.getName());for(var item:all)item.setAccessible(true);return Arrays.asList(all);}
    public Field staticField(Class<?> type,Class<?> fieldType)throws NoSuchFieldException {
        check();List<Field> result=new ArrayList<>();for(var field:type.getDeclaredFields())if(field.getType()==fieldType && Modifier.isStatic(field.getModifiers()))result.add(field);
        if(result.size()!=1)throw new NoSuchFieldException("Static field result is not unique");var field=result.get(0);field.setAccessible(true);return field;
    }
    public Object getStatic(Class<?> type,String name)throws ReflectiveOperationException {return read(field(type,name),null);}
    public Field fieldOfType(Class<?> owner,Class<?> type)throws NoSuchFieldException {
        check();List<Field> matches=fieldsOfType(owner,type);
        if(matches.size()!=1)throw new NoSuchFieldException("Field type is not unique");return matches.get(0);
    }
    public Object read(Field field,Object receiver)throws ReflectiveOperationException {check();return field.get(receiver);}
    public Object call(Method method,Object receiver,Object... arguments)throws ReflectiveOperationException {check();return method.invoke(receiver,arguments);}
    public Object create(Constructor<?> constructor,Object... arguments)throws ReflectiveOperationException {check();return constructor.newInstance(arguments);}
    public Object invokeOriginal(Member member,Object receiver,Object[] arguments)throws Throwable {check();return backend.invokeOriginal(member,receiver,arguments);}
    public void finishDiscovery(){if(locator!=null)locator.close();}
    public void close(){finishDiscovery();if(backend!=null)backend.close();classes.clear();fields.clear();instanceFields.clear();typedFields.clear();declaredMethods.clear();invocations.clear();alternateClasses.clear();scriptMenuTypes.clear();pending.remove();}
    public Class<?> type(String name) throws ClassNotFoundException {
        check();
        Class<?> value = classes.get(name);
        if (value == null) {
            value = Class.forName(name, false, loader);
            classes.put(name, value);
        }
        return value;
    }

    public List<Method> named(Class<?> type, String name) throws NoSuchMethodException {
        check();
        List<Method> found = new ArrayList<>();
        for (Method m : methods(type))
            if ((name.isEmpty() || m.getName().equals(name)) && !m.isBridge() && !m.isSynthetic()) {
                m.setAccessible(true);
                found.add(m);
            }
        if (found.isEmpty()) throw new NoSuchMethodException(type.getName() + "#" + name);
        return found;
    }

    public Method method(Class<?> type, String name, Class<?> returns, Class<?>... params)
            throws NoSuchMethodException {
        check();
        List<Method> found = new ArrayList<>();
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods())
                if ((name.isEmpty() || m.getName().equals(name))
                        && m.getReturnType() == returns
                        && Arrays.equals(params, m.getParameterTypes())
                        && !m.isBridge()
                        && !m.isSynthetic()) found.add(m);
            if (!found.isEmpty()) break;
        }
        return unique(found);
    }

    public Method unique(List<Method> methods) throws NoSuchMethodException {
        check();
        if (methods.size() != 1) throw new NoSuchMethodException("定位结果不唯一（" + methods.size() + "）");
        Method m = methods.get(0);
        m.setAccessible(true);
        return m;
    }

    public Method strings(String scope, String... texts) throws Throwable {
        return unique(findStrings(scope, texts));
    }
    public List<Method> findStrings(String scope,String... texts)throws Throwable { check();return locator.find(scope,texts); }
    public Method signature(String scope,Class<?> returns,Class<?>... parameters)throws Throwable { check();return unique(locator.signature(scope,returns,parameters)); }
    public List<Method> findSignature(String scope,Class<?> returns,Class<?>... parameters)throws Throwable { check();return locator.signature(scope,returns,parameters); }
    public List<Method> invoking(String scope,Method target)throws Throwable { check();return locator.invoking(scope,target); }
    public List<Method> invoked(String scope,Method target)throws Throwable { check();return locator.invoked(scope,target); }
    public String methodDescription(Method target) { check();return target.toString(); }
    public List<Class<?>> typesWithField(Class<?> type)throws Throwable {check();return locator.typesWithField(type);}
    public List<Field> usedFields(Method method,boolean writes)throws Throwable {check();return locator.usedFields(method,writes);}

    public Field field(Class<?> type, String name) throws NoSuchFieldException {
        check();
        var key = new FieldKey(type,name,false);
        Field cached = fields.get(key);
        if (cached != null) return cached;
        for (Class<?> c = type; c != null; c = c.getSuperclass())
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                fields.put(key, f);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        throw new NoSuchFieldException(type.getName()+"#"+name);
    }

    public Object get(Object target, String name) throws ReflectiveOperationException {
        return read(field(target.getClass(), name),target);
    }

    public void set(Object target, String name, Object value) throws ReflectiveOperationException {
        write(field(target.getClass(),name),target,value);
    }

    public void write(Field f,Object target,Object value)throws ReflectiveOperationException {
        check();
        Class<?> t = f.getType();
        if (value instanceof Number n && t.isPrimitive()) {
            if (t == int.class) value = n.intValue();
            else if (t == long.class) value = n.longValue();
            else if (t == short.class) value = n.shortValue();
            else if (t == byte.class) value = n.byteValue();
            else if (t == float.class) value = n.floatValue();
            else if (t == double.class) value = n.doubleValue();
        }
        f.set(target, value);
    }

    @Override public ShellRuntime.HookHandle overrideStatic(Class<?> owner,String name,Object value)throws ReflectiveOperationException {
        check();
        Field target=field(owner,name);
        if(!Modifier.isStatic(target.getModifiers()))throw new IllegalArgumentException("Static field required");
        Object previous=target.get(null);
        target.set(null,value);
        return new ShellRuntime.HookHandle(){
            private boolean closed;
            public synchronized void close(){
                if(closed)return;
                // Cleanup owns only the captured replacement, even after its session has closed.
                try{restoreStatic(target,value,previous);closed=true;}
                catch(ReflectiveOperationException failure){throw new IllegalStateException("Field restoration failed",failure);}
            }
        };
    }

    private static void restoreStatic(Field target,Object replacement,Object previous)throws ReflectiveOperationException {
        if(Objects.deepEquals(target.get(null),replacement))target.set(null,previous);
    }

    public void requireFields(Class<?> type, String... names) throws NoSuchFieldException {
        for (String name : names) field(type, name);
    }

    public Object invoke(Object receiver, String name, Object... args)
            throws ReflectiveOperationException {
        check();
        var argumentTypes=new ArrayList<Class<?>>(args.length);
        for(Object argument:args)argumentTypes.add(argument==null?Void.class:argument.getClass());
        var key=new Invocation(name,argumentTypes);
        var cache=invocations.computeIfAbsent(receiver.getClass(),ignored->new ConcurrentHashMap<>());
        Method cached=cache.get(key);
        if(cached!=null)return call(cached,receiver,args);
        List<Method> candidates = new ArrayList<>();
        for (Class<?> c = receiver.getClass(); c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods())
                if (m.getName().equals(name)
                        && m.getParameterCount() == args.length
                        && !m.isBridge()) {
                    boolean matches = true;
                    Class<?>[] p = m.getParameterTypes();
                    for (int i = 0; i < p.length; i++)
                        if ((args[i]==null && p[i].isPrimitive()) || (args[i] != null && !boxed(p[i]).isInstance(args[i]))) matches = false;
                    if (matches) candidates.add(m);
                }
            if (!candidates.isEmpty()) break;
        }
        Method target=unique(candidates);
        cache.put(key,target);
        return call(target,receiver,args);
    }

    private Class<?> boxed(Class<?> t) {
        if (t == int.class) return Integer.class;
        if (t == long.class) return Long.class;
        if (t == boolean.class) return Boolean.class;
        if (t == short.class) return Short.class;
        if (t == byte.class) return Byte.class;
        if (t == char.class) return Character.class;
        if (t == float.class) return Float.class;
        if (t == double.class) return Double.class;
        return t;
    }

    public void begin() {
        check();
        pending.get().clear();
    }

    public void commit() {
        check();
        pending.get().clear();
    }

    public void rollback() {
        for (int i=pending.get().size()-1;i>=0;i--)
            try {
                pending.get().get(i).close();
            } catch (Throwable ignored) {
            }
        pending.get().clear();
    }

    public ShellRuntime.HookHandle hook(Member member,ShellRuntime.HookCallback before,ShellRuntime.HookCallback after)throws Throwable {
        check();ShellRuntime.HookCallback first=before==null?null:call->{if(active.getAsBoolean())try{before.invoke(call);}catch(Throwable failure){backend.callbackFailure(member,failure);throw failure;}};
        ShellRuntime.HookCallback second=after==null?null:call->{if(active.getAsBoolean())try{after.invoke(call);}catch(Throwable failure){backend.callbackFailure(member,failure);throw failure;}};
        var handle=backend.hook(member,first,second);pending.get().add(handle);return handle;
    }
    public void constructors(Class<?> type,ShellRuntime.HookCallback after)throws Throwable {for(var member:constructors(type))hook(member,null,after);}
    public boolean deoptimize(Member member)throws Throwable { check();return backend.deoptimize(member); }
}
