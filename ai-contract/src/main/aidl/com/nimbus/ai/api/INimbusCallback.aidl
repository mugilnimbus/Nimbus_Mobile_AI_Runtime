package com.nimbus.ai.api;

oneway interface INimbusCallback {
    /** One event as JSON, at most 32,768 characters. */
    void onEvent(String event) = 1;
}
