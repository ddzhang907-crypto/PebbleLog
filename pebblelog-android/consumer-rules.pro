-keep,allowoptimization interface dev.pebblelog.internal.RecordVisitor { *; }
-keepclassmembers class * implements dev.pebblelog.internal.RecordVisitor {
    public boolean onRecord(long,long,long,int,int,int,int,int,byte[],byte[]);
}

-keep,allowoptimization interface dev.pebblelog.internal.SnapshotVisitor { *; }
-keepclassmembers class * implements dev.pebblelog.internal.SnapshotVisitor {
    public boolean onSnapshot(java.lang.String,java.lang.String,int,long);
}

-keep,allowoptimization class dev.pebblelog.internal.FrameCrypto {
    public static int transform(boolean,byte[],byte[],byte[],byte[]);
}

# JNI_OnLoad looks up this class and registers these exact JVM descriptors.
-keep,allowoptimization class dev.pebblelog.internal.NativeSmoke {
    public static native java.lang.String buildInfo();
    public static native long pageSize();
    public static native long subtract(int, int);
}

-keep,allowoptimization class dev.pebblelog.internal.NativeBridge {
    public static native int nativeInit(byte[]);
    public static native boolean nativeConfigure(int[], java.lang.String[], int[]);
    public static native boolean nativeBeginIngress();
    public static native void nativeAbortIngress();
    public static native boolean nativeOpen(java.lang.String, java.lang.String, int, long, int, int, byte[]);
    public static native int nativeFlush(boolean, long);
    public static native long[] nativeHookStats();
    public static native boolean nativeHookProbe(boolean);
    public static native boolean nativeHookEnabled(boolean);
    public static native long[] nativeStats();
    public static native void nativeExpireCache(java.lang.String,java.lang.String);
    public static native boolean nativeSetStorageLimits(java.lang.String,long[]);
    public static native int nativeReserveStorage(java.lang.String,java.lang.String,int,long);
    public static native long[] nativeStorageUsage(java.lang.String,java.lang.String);
    public static native int nativeLockStorage(java.lang.String,int);
    public static native boolean nativeSnapshot(dev.pebblelog.internal.SnapshotVisitor);
    public static native java.lang.String nativeInspect(java.lang.String,int,long,java.lang.String,java.lang.String,dev.pebblelog.internal.RecordVisitor,long[]);
    public static native int nativeClose(long);
    public static native java.lang.String nativeCopyEncrypted(java.lang.String,java.lang.String,java.lang.String,int);
    public static native java.lang.String nativeReadSegment(java.lang.String, dev.pebblelog.internal.RecordVisitor);
    public static native int nativeWrite(int, java.lang.String, java.lang.String, int);
}
