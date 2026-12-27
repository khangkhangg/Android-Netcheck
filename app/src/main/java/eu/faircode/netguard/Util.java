package eu.faircode.netguard;

/** Natives that netguard.c exports beside ServiceSinkhole. From NetGuard, GPLv3. */
public class Util {
    static {
        System.loadLibrary("netguard");
    }

    public static native String jni_getprop(String name);

    public static native boolean is_numeric_address(String ip);

    public static native void dump_memory_profile();
}
