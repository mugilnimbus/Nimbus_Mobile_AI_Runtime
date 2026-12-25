package com.nimbus.ai.spike.npu;

final class Engine {
    static { System.loadLibrary("npu_engine"); }

    static native long open(String model, String draft, String context);
    static native byte[] write(long engine, String prompt, int limit);
    static native void close(long engine);
}
