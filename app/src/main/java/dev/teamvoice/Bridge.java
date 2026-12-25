package dev.teamvoice;

/** All handles refer to a single session generation, never a native memory address. */
final class Bridge {
    static { System.loadLibrary("teamvoice"); }

    static native String identity(String imported);
    static native long open(String login);
    static native boolean command(long handle, String json);
    static native String poll(long handle);
    static native byte[] avatar(long handle, String name);
    static native void capture(long handle, short[] mono, int target, long context);
    static native boolean play(long handle, short[] stereo);
    static native void close(long handle);
}
