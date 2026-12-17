package com.ridermesh.lab.audio;

/** JNI entry points; package-private, invoked only by the owned codec wrappers. */
final class NativeOpusBridge {
    static { System.loadLibrary("ridermesh_opus"); }
    private NativeOpusBridge() {}
    static native String version();
    static native long createEncoder();
    static native long createDecoder();
    static native int setBitrate(long handle, int bitrate);
    static native int encode(long handle, short[] pcm, byte[] packet);
    static native int decode(long handle, byte[] packet, short[] pcm, boolean fec);
    static native int resetDecoder(long handle);
    static native void destroyEncoder(long handle);
    static native void destroyDecoder(long handle);
}
