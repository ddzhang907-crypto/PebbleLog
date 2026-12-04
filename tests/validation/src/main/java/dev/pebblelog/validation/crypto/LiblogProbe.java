package dev.pebblelog.validation.crypto;

final class LiblogProbe {
    static { System.loadLibrary("liblog_probe"); }
    private LiblogProbe() {}
    static native boolean takeLogger();
    static native int received();
    static native int emit(String marker, boolean sdk);
}
