package io.github.alikh31.skyglass;

/** A head-tracking source on the glasses. */
interface GlassesImu {
    void start();

    void stop();

    int usbDeviceId();
}
