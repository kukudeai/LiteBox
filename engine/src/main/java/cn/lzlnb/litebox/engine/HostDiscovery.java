package cn.lzlnb.litebox.engine;

import android.content.Context;
import android.util.AtomicFile;

import org.json.*;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.wrap.DexMethod;

import java.io.File;
import java.lang.reflect.Method;
import java.util.*;

/** One on-demand scanner per discovery batch. Persist descriptors, never ClassLoader instances. */
public final class HostDiscovery implements Hook_utils.Locator, AutoCloseable {
    private final Context context;
    private final ClassLoader loader;
    private final File root;
    private final String namespace;
    private AtomicFile cacheFile;
    private JSONObject cache;
    private DexKitBridge bridge;
    private DexKitBridge createBridge() {
        System.loadLibrary("dexkit");
        return DexKitBridge.create(context.getApplicationInfo().sourceDir);
    }

    public HostDiscovery(Context context, ClassLoader loader, File root, String namespace) {
        if (!namespace.matches("[A-Za-z0-9._-]*")) throw new IllegalArgumentException("Invalid locator namespace");
        this.context=context;
        this.loader=loader;
        this.root=root;
        this.namespace=namespace;
    }

    // Entry, identity and child scopes frequently never scan. Avoid package lookups and disk I/O at attach.
    private void ensureCache() throws Exception {
        if (cache!=null) return;
        var pkg = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
        String version =
                pkg.getLongVersionCode()
                        + "-"
                        + new File(context.getApplicationInfo().sourceDir).length()
                        + "-"
                        + pkg.lastUpdateTime;
        cacheFile = new AtomicFile(new File(root, "locators-" + namespace + version + ".json"));
        JSONObject existing;
        try {
            existing =
                    new JSONObject(
                            new String(
                                    cacheFile.readFully(),
                                    java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception ignored) {
            existing = new JSONObject();
        }
        cache = BuildConfig.LOCATOR_REVISION.equals(existing.optString("_revision"))
                ? existing : new JSONObject().put("_revision", BuildConfig.LOCATOR_REVISION);
    }

    public synchronized List<Method> find(String scope, String[] texts) throws Exception {
        ensureCache();
        if (!validScope(scope,true) || texts.length == 0 || texts.length > 8)
            throw new SecurityException("Invalid locator scope");
        String key = scope + "\n" + String.join("\n", texts);
        JSONArray saved = cache.optJSONArray(key);
        if (saved != null) {
            List<Method> resolved = new ArrayList<>();
            try {
                for (int i = 0; i < saved.length(); i++)
                    resolved.add(new DexMethod(saved.getString(i)).getMethodInstance(loader));
                return resolved;
            } catch (Exception ignored) {
                cache.remove(key);
            }
        }
        if (bridge == null) {
            bridge = createBridge();
        }
        var query = FindMethod.create().matcher(MethodMatcher.create().usingStrings(texts));
        // Some QQ releases move host implementations to root obfuscated packages.
        // A caller must still supply anchors and filter the resulting signatures.
        if (!scope.isEmpty()) query.searchPackages(scope);
        var found = bridge.findMethod(query);
        List<Method> result = new ArrayList<>();
        JSONArray descriptors = new JSONArray();
        for (var item : found) {
            result.add(item.getMethodInstance(loader));
            descriptors.put(item.getDescriptor());
        }
        // A missing locator may live in a later-loaded split. Do not cache negative results.
        if (!result.isEmpty()) {
            cache.put(key, descriptors);
            var output = cacheFile.startWrite();
            try {
                output.write(cache.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                cacheFile.finishWrite(output);
            } catch (Exception e) {
                cacheFile.failWrite(output);
                throw e;
            }
        }
        return result;
    }

    public synchronized void close() {
        if (bridge != null) {
            bridge.close();
            bridge = null;
        }
    }

    public synchronized List<Method> invoking(String scope, Method target) throws Exception {
        return related(scope, target, false);
    }

    public synchronized List<Method> invoked(String scope, Method target) throws Exception {
        return related(scope, target, true);
    }

    private List<Method> related(String scope, Method target, boolean callees) throws Exception {
        ensureCache();
        if (!validScope(scope,true)) throw new SecurityException("Invalid locator scope");
        String key = (callees ? "invoked:" : "invoking:") + scope + ":" + target;
        JSONArray saved = cache.optJSONArray(key);
        if (saved != null) {
            try {
                List<Method> result = new ArrayList<>();
                for (int i = 0; i < saved.length(); i++) {
                    result.add(new DexMethod(saved.getString(i)).getMethodInstance(loader));
                }
                return result;
            } catch (Exception ignored) {
                cache.remove(key);
            }
        }
        if (bridge == null) {
            bridge = createBridge();
        }
        var matcher = MethodMatcher.create();
        if (callees) matcher.addCaller(new MethodMatcher(target));
        else matcher.addInvoke(new MethodMatcher(target));
        var query=FindMethod.create().matcher(matcher);
        if(!scope.isEmpty())query.searchPackages(scope);
        var found = bridge.findMethod(query);
        List<Method> result = new ArrayList<>();
        JSONArray descriptors = new JSONArray();
        for (var item : found) {
            result.add(item.getMethodInstance(loader));
            descriptors.put(item.getDescriptor());
        }
        if (!result.isEmpty()) {
            cache.put(key, descriptors);
            var output = cacheFile.startWrite();
            try {
                output.write(cache.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                cacheFile.finishWrite(output);
            } catch (Exception failure) {
                cacheFile.failWrite(output);
                throw failure;
            }
        }
        return result;
    }

    public synchronized List<Method> signature(String scope,Class<?> returns,Class<?>[] parameters)throws Exception {
        ensureCache();
        if(!validScope(scope,true) || parameters.length>16)throw new SecurityException("Invalid locator scope");
        String key="signature:"+scope+":"+returns.getName()+":"+Arrays.toString(parameters);
        JSONArray saved=cache.optJSONArray(key);
        if(saved!=null)try { List<Method> result=new ArrayList<>();for(int i=0;i<saved.length();i++)result.add(new DexMethod(saved.getString(i)).getMethodInstance(loader));return result; }catch(Exception ignored){cache.remove(key);}
        if(bridge==null){bridge=createBridge();}
        // Class.getName() uses JVM array descriptors, while DexKit's String
        // overload compares Java type names (List[], int[], String[][]).
        // Its Class overload performs the required conversion for every rank.
        var query=FindMethod.create().matcher(MethodMatcher.create().returnType(returns).paramTypes(parameters));
        if(!scope.isEmpty())query.searchPackages(scope);
        var found=bridge.findMethod(query);
        List<Method> result=new ArrayList<>();JSONArray descriptors=new JSONArray();
        for(var item:found){
            // void(Canvas) 等签名也会命中构造方法，不能把它们解析为 Method。
            if(item.isConstructor() || item.isStaticInitializer())continue;
            try {
                result.add(item.getMethodInstance(loader));
                descriptors.put(item.getDescriptor());
            } catch(ReflectiveOperationException | LinkageError unavailable) {
                // 全包扫描可命中当前设备尚未加载的可选依赖，继续解析其余候选。
                if(!scope.isEmpty())throw unavailable;
            }
        }
        if(!result.isEmpty()){cache.put(key,descriptors);var output=cacheFile.startWrite();try{output.write(cache.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));cacheFile.finishWrite(output);}catch(Exception e){cacheFile.failWrite(output);throw e;}}
        return result;
    }

    private boolean validScope(String scope,boolean empty) {
        if(scope.isEmpty())return empty;
        if(context.getPackageName().equals("com.miui.screenrecorder"))return scope.equals("com.miui.screenrecorder")||scope.startsWith("com.miui.screenrecorder.");
        return scope.startsWith("com.tencent");
    }
    private void openBridge()throws Exception {
        if(bridge==null){bridge=createBridge();}
    }
    public synchronized List<Class<?>> typesWithField(Class<?> type)throws Exception {
        ensureCache();
        String key="field-owner:"+type.getName();var saved=cache.optJSONArray(key);var result=new ArrayList<Class<?>>();
        if(saved!=null)try{for(int i=0;i<saved.length();i++)result.add(Class.forName(saved.getString(i),false,loader));return result;}catch(Exception stale){result.clear();cache.remove(key);}
        openBridge();var found=bridge.findClass(org.luckypray.dexkit.query.FindClass.create().matcher(org.luckypray.dexkit.query.matchers.ClassMatcher.create().addFieldForType(type)));
        var rows=new JSONArray();for(var item:found){Class<?> c=item.getInstance(loader);result.add(c);rows.put(c.getName());}
        if(!result.isEmpty()){cache.put(key,rows);saveCache();}return result;
    }
    public synchronized List<java.lang.reflect.Field> usedFields(Method method,boolean writes)throws Exception {
        ensureCache();
        String key="used-fields:"+writes+":"+new DexMethod(method).toString();var saved=cache.optJSONArray(key);var result=new ArrayList<java.lang.reflect.Field>();
        if(saved!=null)try{for(int i=0;i<saved.length();i++){var f=new org.luckypray.dexkit.wrap.DexField(saved.getString(i)).getFieldInstance(loader,false);f.setAccessible(true);result.add(f);}return result;}catch(Exception stale){result.clear();cache.remove(key);}
        openBridge();var data=bridge.getMethodData(method);var rows=new JSONArray();
        for(var usage:data.getUsingFields())if(usage.getUsingType().name().equals(writes?"Write":"Read")){
            var f=usage.getField().getFieldInstance(loader);f.setAccessible(true);if(!result.contains(f)){result.add(f);rows.put(usage.getField().getDescriptor());}
        }
        if(!result.isEmpty()){cache.put(key,rows);saveCache();}return result;
    }
    private void saveCache()throws Exception {
        var output=cacheFile.startWrite();try{output.write(cache.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));cacheFile.finishWrite(output);}catch(Exception e){cacheFile.failWrite(output);throw e;}
    }
}
