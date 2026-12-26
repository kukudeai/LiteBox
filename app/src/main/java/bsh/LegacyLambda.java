package bsh;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** Runtime representation of a Java 8 lambda expression. */
public class LegacyLambda implements InvocationHandler {
    private static final AtomicLong NEXT_ID = new AtomicLong();

    private final NameSpace capturedNameSpace;
    private final String[] parameterNames;
    private final Interpreter interpreter;
    private final BshMethod compiledMethod;
    private final Map<Class, Object> interfaceCache = new HashMap<Class, Object>();

    public LegacyLambda(This capturedThis, String commaSeparatedParameters, String body) {
        this(capturedThis == null ? null : capturedThis.namespace,
            capturedThis == null ? null : capturedThis.declaringInterpreter,
            commaSeparatedParameters, body);
    }

    /** Capture the exact evaluation namespace, including try/if/loop block locals. */
    public LegacyLambda(CallStack capturedCallStack, Interpreter interpreter,
            String commaSeparatedParameters, String body) {
        this(capturedCallStack == null ? null : capturedCallStack.top(),
            interpreter, commaSeparatedParameters, body);
    }

    private LegacyLambda(NameSpace capturedNameSpace, Interpreter interpreter,
            String commaSeparatedParameters, String body) {
        if (capturedNameSpace == null)
            throw new IllegalArgumentException("Lambda 缺少 BeanShell 上下文");
        this.capturedNameSpace = capturedNameSpace;
        this.parameterNames = splitParameterNames(commaSeparatedParameters);
        this.interpreter = interpreter;
        if (interpreter == null)
            throw new IllegalArgumentException("Lambda 缺少所属解释器");
        this.compiledMethod = compile(body == null ? "" : body);
    }

    public synchronized Object asInterface(Class interfaceType) throws UtilEvalError {
        Method functionalMethod = findFunctionalMethod(interfaceType);
        if (functionalMethod == null)
            throw new UtilEvalError("目标不是函数式接口: " + interfaceType);
        int expected = expectedParameterCount();
        if (expected >= 0 && functionalMethod.getParameterTypes().length != expected)
            throw new UtilEvalError("Lambda 参数数不匹配: 接口需要 "
                + functionalMethod.getParameterTypes().length + " 个参数, Lambda 定义了 "
                + expected + " 个");

        Object proxy = interfaceCache.get(interfaceType);
        if (proxy != null)
            return proxy;

        ClassLoader loader = interfaceType.getClassLoader();
        if (loader == null)
            loader = LegacyLambda.class.getClassLoader();
        proxy = Proxy.newProxyInstance(loader, new Class[] { interfaceType }, this);
        interfaceCache.put(interfaceType, proxy);
        return proxy;
    }

    protected int expectedParameterCount() {
        return parameterNames.length;
    }

    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if (method.getDeclaringClass() == Object.class)
            return invokeObjectMethod(proxy, method, args);
        if (method.isDefault())
            return invokeDefaultMethod(proxy, method, args);

        Object result;
        try {
            result = invokeFunctional(method, args == null ? new Object[0] : args);
        } catch (Throwable error) {
            if (isEventStyleVoidCallback(method)
                    && interpreter.handleCallbackError(error))
                return null;
            throw error;
        }
        if (method.getReturnType() == Void.TYPE)
            return null;
        Object value = result == null ? Primitive.NULL : result;
        try {
            return Primitive.unwrap(Types.castObject(value, method.getReturnType(), Types.ASSIGNMENT));
        } catch (UtilEvalError e) {
            throw new EvalError("Lambda 返回值无法转为 " + method.getReturnType().getName()
                + ": " + e.getMessage(), SimpleNode.JAVACODE,
                new CallStack(capturedNameSpace));
        }
    }

    private boolean isEventStyleVoidCallback(Method method) {
        if (method.getReturnType() != Void.TYPE)
            return false;
        String interfaceName = method.getDeclaringClass().getName();
        // Consumers participate in synchronous stream/control flow; their
        // exceptions must keep propagating to the caller. Android listeners,
        // Runnable, and custom void SAM callbacks are host event boundaries.
        return !interfaceName.startsWith("java.util.function.");
    }

    protected Object invokeFunctional(Method functionalMethod, Object[] args) throws Throwable {
        if (args.length != parameterNames.length)
            throw new EvalError("Lambda 参数数不匹配: 定义了 " + parameterNames.length
                + " 个, 实际收到 " + args.length + " 个", SimpleNode.JAVACODE,
                new CallStack(capturedNameSpace));

        Object[] invocationArgs = new Object[args.length];
        Class[] parameterTypes = functionalMethod == null ? null : functionalMethod.getParameterTypes();
        for (int i = 0; i < args.length; i++) {
            Object value = args[i];
            if (value == null)
                invocationArgs[i] = Primitive.NULL;
            else if (parameterTypes != null)
                invocationArgs[i] = Primitive.wrap(value, parameterTypes[i]);
            else
                invocationArgs[i] = value;
        }
        return compiledMethod.invoke(invocationArgs, interpreter);
    }

    private BshMethod compile(String body) {
        NameSpace closure = new NameSpace(capturedNameSpace, "Java 8 Lambda Closure");
        String methodName = "__bshLambda$" + NEXT_ID.incrementAndGet();
        StringBuilder source = new StringBuilder(methodName).append('(');
        for (int i = 0; i < parameterNames.length; i++) {
            if (i > 0)
                source.append(',');
            source.append(parameterNames[i]);
        }
        source.append(") {").append(body).append("}");
        try {
            interpreter.eval(new java.io.StringReader(source.toString()), closure, "Java 8 Lambda");
            BshMethod method = closure.getMethod(methodName,
                new Class[parameterNames.length], true);
            if (method == null)
                throw new IllegalArgumentException("Lambda 编译后未找到方法");
            return method;
        } catch (EvalError e) {
            throw new IllegalArgumentException("Lambda 函数体编译失败: "
                + e.getMessage(), e);
        } catch (UtilEvalError e) {
            throw new IllegalArgumentException("Lambda 函数体绑定失败: "
                + e.getMessage(), e);
        }
    }

    public Object call(Object... args) throws Throwable { return invokeFunctional(null, normalize(args)); }
    public Object apply(Object value) throws Throwable { return invokeFunctional(null, new Object[] { value }); }
    public Object apply(Object left, Object right) throws Throwable { return invokeFunctional(null, new Object[] { left, right }); }
    public void accept(Object value) throws Throwable { invokeFunctional(null, new Object[] { value }); }
    public void accept(Object left, Object right) throws Throwable { invokeFunctional(null, new Object[] { left, right }); }
    public boolean test(Object value) throws Throwable { return toBoolean(invokeFunctional(null, new Object[] { value })); }
    public boolean test(Object left, Object right) throws Throwable { return toBoolean(invokeFunctional(null, new Object[] { left, right })); }
    public Object get() throws Throwable { return invokeFunctional(null, new Object[0]); }
    public void run() throws Throwable { invokeFunctional(null, new Object[0]); }
    public int compare(Object left, Object right) throws Throwable { return toNumber(invokeFunctional(null, new Object[] { left, right })).intValue(); }
    public int applyAsInt(Object value) throws Throwable { return toNumber(invokeFunctional(null, new Object[] { value })).intValue(); }
    public long applyAsLong(Object value) throws Throwable { return toNumber(invokeFunctional(null, new Object[] { value })).longValue(); }
    public double applyAsDouble(Object value) throws Throwable { return toNumber(invokeFunctional(null, new Object[] { value })).doubleValue(); }

    public static boolean isFunctionalInterface(Class type) {
        return findFunctionalMethod(type) != null;
    }

    static Method findFunctionalMethod(Class type) {
        if (type == null || !type.isInterface())
            return null;
        Method selected = null;
        String selectedKey = null;
        Method[] methods = type.getMethods();
        for (int i = 0; i < methods.length; i++) {
            Method method = methods[i];
            int modifiers = method.getModifiers();
            if (Modifier.isStatic(modifiers) || !Modifier.isAbstract(modifiers)
                || method.isDefault() || isObjectMethod(method))
                continue;
            String key = signatureKey(method);
            if (selected == null) {
                selected = method;
                selectedKey = key;
            } else if (!selectedKey.equals(key)) {
                return null;
            } else if (selected.getReturnType().isAssignableFrom(method.getReturnType())) {
                selected = method;
            }
        }
        return selected;
    }

    private static Object invokeDefaultMethod(Object proxy, Method method, Object[] args) throws Throwable {
        MethodType type = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
        MethodHandle handle = MethodHandles.lookup().findSpecial(
            method.getDeclaringClass(), method.getName(), type, method.getDeclaringClass())
            .bindTo(proxy);
        return handle.invokeWithArguments(args == null ? new Object[0] : args);
    }

    private Object invokeObjectMethod(Object proxy, Method method, Object[] args) {
        String name = method.getName();
        if ("toString".equals(name))
            return "BeanShell Lambda";
        if ("hashCode".equals(name))
            return Integer.valueOf(System.identityHashCode(proxy));
        if ("equals".equals(name))
            return Boolean.valueOf(proxy == (args == null ? null : args[0]));
        return null;
    }

    private static boolean isObjectMethod(Method method) {
        try {
            Object.class.getMethod(method.getName(), method.getParameterTypes());
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    private static String signatureKey(Method method) {
        StringBuilder key = new StringBuilder(method.getName()).append('(');
        Class[] types = method.getParameterTypes();
        for (int i = 0; i < types.length; i++)
            key.append(types[i].getName()).append(';');
        return key.append(')').toString();
    }

    private static String[] splitParameterNames(String value) {
        if (value == null || value.length() == 0)
            return new String[0];
        String[] names = value.split(",", -1);
        for (int i = 0; i < names.length; i++)
            names[i] = names[i].trim();
        return names;
    }

    private static Object[] normalize(Object[] args) {
        return args == null ? new Object[0] : args;
    }

    private static boolean toBoolean(Object value) {
        Object unwrapped = Primitive.unwrap(value);
        if (unwrapped instanceof Boolean)
            return ((Boolean) unwrapped).booleanValue();
        throw new IllegalArgumentException("Lambda 返回值不是 boolean: " + unwrapped);
    }

    private static Number toNumber(Object value) {
        Object unwrapped = Primitive.unwrap(value);
        if (unwrapped instanceof Number)
            return (Number) unwrapped;
        throw new IllegalArgumentException("Lambda 返回值不是数字: " + unwrapped);
    }
}
