package de.robv.android.xposed;

public final class XposedHelpers {
    public static Class<?> findClass(String className, ClassLoader classLoader) { return null; }
    public static Class<?> findClassIfExists(String className, ClassLoader classLoader) { return null; }
    public static Object getObjectField(Object obj, String fieldName) { return null; }
    public static void setObjectField(Object obj, String fieldName, Object value) {}
    public static boolean getBooleanField(Object obj, String fieldName) { return false; }
    public static void setBooleanField(Object obj, String fieldName, boolean value) {}
    public static int getIntField(Object obj, String fieldName) { return 0; }
    public static void setIntField(Object obj, String fieldName, int value) {}
    public static float getFloatField(Object obj, String fieldName) { return 0f; }
    public static void setFloatField(Object obj, String fieldName, float value) {}
    public static long getLongField(Object obj, String fieldName) { return 0L; }
    public static void setLongField(Object obj, String fieldName, long value) {}
    public static Object getStaticObjectField(Class<?> clazz, String fieldName) { return null; }
    public static int getStaticIntField(Class<?> clazz, String fieldName) { return 0; }
    public static Object callMethod(Object obj, String methodName, Object... args) { return null; }
    public static Object callStaticMethod(Class<?> clazz, String methodName, Object... args) { return null; }
}
