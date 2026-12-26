package com.nimbus.ai.runtime.control;

/** One-way, so the server never waits for the screen. */
oneway interface INimbusStateCallback {
    void onState(String json);
}
