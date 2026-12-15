package com.phinix.middleware.serial;

import java.io.IOException;
import java.time.Duration;

public interface SerialConnection extends AutoCloseable {
    /** Returns -1 on read timeout; disconnections throw IOException. */
    int read(Duration timeout) throws IOException;
    void write(byte[] bytes) throws IOException;
    boolean isOpen();
    @Override void close();
}
