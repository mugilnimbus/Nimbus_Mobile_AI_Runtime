package com.nimbus.ai.contract;

import com.nimbus.ai.contract.IInferenceCallback;

interface IInferenceService {
    String getStatusJson();
    String openSession(String sessionConfigJson);
    String getSessionStatusJson(String sessionId);
    void sendMessage(String sessionId, String requestJson, IInferenceCallback callback);
    void cancelSessionRequest(String sessionId, String requestId);
    String closeSession(String sessionId);
}
