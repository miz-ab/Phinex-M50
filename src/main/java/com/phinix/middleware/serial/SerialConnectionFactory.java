package com.phinix.middleware.serial;

import java.io.IOException;
import java.util.List;

public interface SerialConnectionFactory {
    record PortInfo(String name, String description) {}
    SerialConnection open() throws IOException;
    List<PortInfo> ports();
}
