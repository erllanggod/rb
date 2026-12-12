package com.looplooks.rb;

import android.view.View;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;

/** Minimal cached reflection helpers replacing legacy XposedHelpers. */
final class Reflect {

    private static final ConcurrentHashMap<String, Field> FIELD_CACHE = new ConcurrentHashMap<>();
    private static volatile Method setMeasuredDimMethod;

    private Reflect() {}

    static Class<?> findClass(String name, ClassLoader cl) throws ClassNotFoundException {
        return Class.forName(name, false, cl);
    }

    static Class<?> findClassIfExists(String name, ClassLoader cl) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
        String key = cls.getName() + '#' + name;
        Field cached = FIELD_CACHE.get(key);
        if (cached != null) return cached;
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                FIELD_CACHE.put(key, f);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(cls.getName() + '#' + name);
    }

    static Method findMethod(Class<?> cls, String name, Class<?>... params) throws NoSuchMethodException {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {}
        }
        throw new NoSuchMethodException(cls.getName() + '#' + name);
    }

    static Constructor<?> findConstructor(Class<?> cls, Class<?>... params) throws NoSuchMethodException {
        Constructor<?> c = cls.getDeclaredConstructor(params);
        c.setAccessible(true);
        return c;
    }

    static int getIntField(Object obj, String name) throws Exception {
        return findField(obj.getClass(), name).getInt(obj);
    }

    static boolean getBooleanField(Object obj, String name) throws Exception {
        return findField(obj.getClass(), name).getBoolean(obj);
    }

    static float getFloatField(Object obj, String name) throws Exception {
        return findField(obj.getClass(), name).getFloat(obj);
    }

    static Object getObjectField(Object obj, String name) throws Exception {
        return findField(obj.getClass(), name).get(obj);
    }

    static void setBooleanField(Object obj, String name, boolean value) throws Exception {
        findField(obj.getClass(), name).setBoolean(obj, value);
    }

    static boolean getStaticBooleanField(Class<?> cls, String name) throws Exception {
        return findField(cls, name).getBoolean(null);
    }

    static void setStaticBooleanField(Class<?> cls, String name, boolean value) throws Exception {
        findField(cls, name).setBoolean(null, value);
    }

    static void callSetMeasuredDimension(View v, int w, int h) throws Exception {
        Method m = setMeasuredDimMethod;
        if (m == null) {
            m = View.class.getDeclaredMethod("setMeasuredDimension", int.class, int.class);
            m.setAccessible(true);
            setMeasuredDimMethod = m;
        }
        m.invoke(v, w, h);
    }
}
