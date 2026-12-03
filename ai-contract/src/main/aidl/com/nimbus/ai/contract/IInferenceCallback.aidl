package com.nimbus.ai.contract;

oneway interface IInferenceCallback {
    void onEvent(String eventJson);
}
