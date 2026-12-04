# JNI_OnLoad looks up this class and registers these exact JVM descriptors.
-keep,allowoptimization class dev.pebblelog.internal.NativeSmoke {
    public static native java.lang.String buildInfo();
    public static native long pageSize();
    public static native long subtract(int, int);
}
