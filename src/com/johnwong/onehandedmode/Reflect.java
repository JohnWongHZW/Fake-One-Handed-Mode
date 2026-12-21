package com.johnwong.onehandedmode;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Reflection helper with covariant bridge deduplication and safe optional probing. */
public final class Reflect {
    private Reflect() {}

    public static Class<?> findClass(String name, ClassLoader loader) {
        try {
            return Class.forName(name, false, loader);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(name, e);
        }
    }

    public static Class<?> findClassOrNull(String name, ClassLoader loader) {
        try {
            return Class.forName(name, false, loader);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Field findField(Class<?> type, String name) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        throw new IllegalStateException("Missing field " + type.getName() + "." + name);
    }

    public static Field findFieldOrNull(Class<?> type, String name) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    public static Object getObjectField(Object object, String name) {
        try {
            return findField(object.getClass(), name).get(object);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Object getObjectFieldOrNull(Object object, String name) {
        if (object == null) return null;
        Field f = findFieldOrNull(object.getClass(), name);
        if (f == null) return null;
        try {
            return f.get(object);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static int getIntField(Object object, String name) {
        return (Integer) getObjectField(object, name);
    }

    public static boolean getBooleanField(Object object, String name) {
        return (Boolean) getObjectField(object, name);
    }

    public static void setField(Object object, String name, Object value) {
        try {
            findField(object.getClass(), name).set(object, value);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Method findMethodExact(Class<?> type, String name, Class<?>... args) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, args);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {}
        }
        throw new IllegalStateException("Missing method " + type.getName() + "." + name);
    }

    public static Method findMethodOrNull(Class<?> type, String name, Class<?>... args) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, args);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {}
        }
        return null;
    }

    public static List<Method> named(Class<?> type, String name) {
        List<Method> out = new ArrayList<>();
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name)) {
                    m.setAccessible(true);
                    out.add(m);
                }
            }
        }
        return out;
    }

    public static Object callMethod(Object object, String name, Object... args) {
        return call(object.getClass(), object, name, args);
    }

    public static Object callStaticMethod(Class<?> type, String name, Object... args) {
        return call(type, null, name, args);
    }

    private static Object call(Class<?> type, Object object, String name, Object[] args) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            List<Method> matches = new ArrayList<>();
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name) || m.getParameterCount() != args.length
                        || (object == null && !Modifier.isStatic(m.getModifiers()))) {
                    continue;
                }
                Class<?>[] p = m.getParameterTypes();
                boolean compatible = true;
                for (int i = 0; i < p.length; i++) {
                    if (args[i] == null ? p[i].isPrimitive() : !boxed(p[i]).isInstance(args[i])) {
                        compatible = false;
                        break;
                    }
                }
                if (compatible) matches.add(m);
            }
            Method candidate = null;
            for (Method m : matches) {
                if (isReturnBridge(m, matches)) continue;
                if (candidate != null) throw new IllegalStateException("Ambiguous method " + name + ": " + matches);
                candidate = m;
            }
            if (candidate != null) {
                try {
                    candidate.setAccessible(true);
                    return candidate.invoke(object, args);
                } catch (InvocationTargetException e) {
                    throw new IllegalStateException(name + ": " + e.getCause(), e.getCause());
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(name, e);
                }
            }
        }
        throw new IllegalStateException("Missing method " + type.getName() + "." + name);
    }

    private static boolean isReturnBridge(Method method, List<Method> matches) {
        if (!method.isBridge()) return false;
        for (Method real : matches) {
            if (!real.isBridge()
                    && Arrays.equals(method.getParameterTypes(), real.getParameterTypes())
                    && Modifier.isStatic(method.getModifiers()) == Modifier.isStatic(real.getModifiers())
                    && method.getReturnType().isAssignableFrom(real.getReturnType())) {
                return true;
            }
        }
        return false;
    }

    private static Class<?> boxed(Class<?> c) {
        if (c == int.class) return Integer.class;
        if (c == boolean.class) return Boolean.class;
        if (c == long.class) return Long.class;
        if (c == float.class) return Float.class;
        if (c == double.class) return Double.class;
        if (c == byte.class) return Byte.class;
        if (c == short.class) return Short.class;
        if (c == char.class) return Character.class;
        return c;
    }
}
