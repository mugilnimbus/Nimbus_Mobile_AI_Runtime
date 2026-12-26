package com.nimbus.ai.runtime.control;

import com.nimbus.ai.runtime.control.INimbusStateCallback;

/** The screen's private connection to the server process: docs/ARCHITECTURE.md. No other app can reach it. */
interface INimbusControl {
    /** One command, see ControlProtocol.kt. The file is only for import_model. A refusal arrives as a problem in the state. */
    void command(String json, in @nullable ParcelFileDescriptor file);
    /** Sends the state soon, and after each change, until unwatch. */
    void watch(INimbusStateCallback callback);
    void unwatch(INimbusStateCallback callback);
}
