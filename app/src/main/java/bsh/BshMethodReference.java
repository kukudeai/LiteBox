package bsh;

import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Runtime representation of a Java 8 method or constructor reference. */
public class BshMethodReference extends LegacyLambda {
    private final This capturedThis;
    private final Object receiver;
    private final String methodName;

    public BshMethodReference(This capturedThis, String receiverExpression, String methodName) {
        super(capturedThis, "", "");
        if (capturedThis == null)
            throw new IllegalArgumentException("方法引用缺少 BeanShell 上下文");
        this.capturedThis = capturedThis;
        this.methodName = methodName;
        this.receiver = resolveReceiver(capturedThis, receiverExpression);
    }

    public synchronized Object asInterface(Class interfaceType) throws UtilEvalError {
        Method functionalMethod = findFunctionalMethod(interfaceType);
        if (functionalMethod == null)
            throw new UtilEvalError("目标不是函数式接口: " + interfaceType);
        return super.asInterface(interfaceType);
    }

    protected int expectedParameterCount() {
        return -1;
    }

    protected Object invokeFunctional(Method functionalMethod, Object[] args) throws Throwable {
        Object[] wrapped = wrapNulls(args);
        Interpreter interpreter = capturedThis.declaringInterpreter;
        CallStack callStack = new CallStack(capturedThis.namespace);
        try {
            if ("new".equals(methodName)) {
                if (receiver instanceof ArrayConstructor) {
                    if (wrapped.length != 1)
                        throw new EvalError("数组构造引用需要一个长度参数",
                            SimpleNode.JAVACODE, callStack);
                    Object lengthValue = Primitive.unwrap(wrapped[0]);
                    if (!(lengthValue instanceof Number))
                        throw new EvalError("数组长度必须是数字",
                            SimpleNode.JAVACODE, callStack);
                    return Array.newInstance(((ArrayConstructor) receiver).componentType,
                        ((Number) lengthValue).intValue());
                }
                if (!(receiver instanceof Class))
                    throw new EvalError("构造器引用的左侧必须是类", SimpleNode.JAVACODE, callStack);
                return Reflect.constructObject((Class) receiver, Primitive.unwrap(wrapped));
            }

            if (receiver instanceof Class) {
                Class type = (Class) receiver;
                try {
                    return Reflect.invokeStaticMethod(interpreter.getClassManager(), type, methodName, wrapped, SimpleNode.JAVACODE);
                } catch (ReflectError e) {
                    if (wrapped.length == 0)
                        throw e;
                    Object target = Primitive.unwrap(wrapped[0]);
                    if (target == null || !type.isInstance(target))
                        throw e;
                    Object[] rest = new Object[wrapped.length - 1];
                    System.arraycopy(wrapped, 1, rest, 0, rest.length);
                    return Reflect.invokeObjectMethod(target, methodName, rest, interpreter,
                        callStack, SimpleNode.JAVACODE);
                }
            }

            return Reflect.invokeObjectMethod(receiver, methodName, wrapped, interpreter,
                callStack, SimpleNode.JAVACODE);
        } catch (InvocationTargetException e) {
            throw e.getTargetException();
        } catch (ReflectError e) {
            throw new EvalError("方法引用调用失败: " + e.getMessage(),
                SimpleNode.JAVACODE, callStack);
        } catch (UtilEvalError e) {
            throw e.toEvalError("方法引用调用失败", SimpleNode.JAVACODE, callStack);
        }
    }

    private static Object resolveReceiver(This capturedThis, String expression) {
        Interpreter interpreter = capturedThis.declaringInterpreter;
        CallStack callStack = new CallStack(capturedThis.namespace);
        if (interpreter == null)
            throw new IllegalArgumentException("方法引用缺少所属解释器");
        String trimmed = expression.trim();
        if (trimmed.endsWith("[]")) {
            try {
                return resolveArrayConstructor(capturedThis.namespace, trimmed);
            } catch (UtilEvalError e) {
                throw new IllegalArgumentException("无法解析数组构造引用: "
                    + expression + "; " + e.getMessage(), e);
            }
        }
        try {
            Object value = interpreter.eval(new java.io.StringReader("return (" + expression + ");"),
                capturedThis.namespace, "Java 8 方法引用");
            if (value instanceof ClassIdentifier)
                return ((ClassIdentifier) value).getTargetClass();
            return value;
        } catch (EvalError expressionError) {
            try {
                Class type = capturedThis.namespace.getClass(expression.trim());
                if (type != null)
                    return type;
            } catch (UtilEvalError ignored) { }
            throw new IllegalArgumentException("无法解析方法引用左侧: " + expression
                + "; " + expressionError.getMessage(), expressionError);
        }
    }

    private static ArrayConstructor resolveArrayConstructor(NameSpace namespace, String expression)
        throws UtilEvalError
    {
        int dimensions = 0;
        String baseName = expression;
        while (baseName.endsWith("[]")) {
            dimensions++;
            baseName = baseName.substring(0, baseName.length() - 2).trim();
        }
        Class baseType = primitiveType(baseName);
        if (baseType == null)
            baseType = namespace.getClass(baseName);
        if (baseType == null)
            throw new UtilEvalError("找不到数组元素类: " + baseName);

        Class componentType = baseType;
        if (dimensions > 1)
            componentType = Array.newInstance(baseType, new int[dimensions - 1]).getClass();
        return new ArrayConstructor(componentType);
    }

    private static Class primitiveType(String name) {
        if ("boolean".equals(name)) return Boolean.TYPE;
        if ("byte".equals(name)) return Byte.TYPE;
        if ("char".equals(name)) return Character.TYPE;
        if ("short".equals(name)) return Short.TYPE;
        if ("int".equals(name)) return Integer.TYPE;
        if ("long".equals(name)) return Long.TYPE;
        if ("float".equals(name)) return Float.TYPE;
        if ("double".equals(name)) return Double.TYPE;
        return null;
    }

    private static final class ArrayConstructor {
        final Class componentType;
        ArrayConstructor(Class componentType) {
            this.componentType = componentType;
        }
    }

    private static Object[] wrapNulls(Object[] args) {
        if (args == null || args.length == 0)
            return new Object[0];
        Object[] wrapped = new Object[args.length];
        for (int i = 0; i < args.length; i++)
            wrapped[i] = args[i] == null ? Primitive.NULL : args[i];
        return wrapped;
    }
}
