# JNI_OnLoad looks up this class and registers these exact JVM descriptors.
-keep,allowoptimization class dev.pebblelog.internal.NativeSmoke {
    public static native java.lang.String buildInfo();
    public static native long pageSize();
    public static native long subtract(int, int);
}

-keep,allowoptimization class dev.pebblelog.internal.NativeBridge {
    public static native int nativeInit(byte[]);
    public static native int nativeWrite(int, java.lang.String, java.lang.String, int);
}
