package com.nimbus.ai.runtime.pictures;

/** The isolated picture process. The answer comes through the pipe, so a decoder that hangs or dies never blocks the server. */
oneway interface IPictureDecoder {
    void decode(in ParcelFileDescriptor picture, in ParcelFileDescriptor pixels);
}
