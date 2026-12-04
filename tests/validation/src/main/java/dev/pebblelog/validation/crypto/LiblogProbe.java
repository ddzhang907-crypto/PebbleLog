package dev.pebblelog.validation.crypto;

final class LiblogProbe {
    static { System.loadLibrary("liblog_probe"); }
    private LiblogProbe() {}
    static native int emit(String marker, boolean sdk);
}
