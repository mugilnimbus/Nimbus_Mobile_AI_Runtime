package com.nimbus.ai.api;

import com.nimbus.ai.api.INimbusCallback;

/** The client contract of Nimbus AI: docs/API.md. The transaction numbers never change. */
interface INimbusService {
    /** Works before access is granted: apiVersion, appVersion and the caller's access. */
    String getInfo() = 1;
    String getStatus() = 2;
    /** request is UTF-8 JSON in a pipe, read to its end. */
    void respond(String requestId, in ParcelFileDescriptor request, in ParcelFileDescriptor[] files, INimbusCallback callback) = 3;
    void cancel(String requestId) = 5;
    /** The client has handled every event up to sequence. */
    oneway void ack(String requestId, int sequence) = 6;
    /** Number 4 was the embed of 2.0.0-beta.1, for texts only. */
    void embed(String requestId, in ParcelFileDescriptor request, in ParcelFileDescriptor[] files, INimbusCallback callback) = 7;
}
