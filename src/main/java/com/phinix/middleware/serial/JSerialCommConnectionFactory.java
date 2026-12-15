package com.phinix.middleware.serial;

import com.fazecast.jSerialComm.SerialPort;
import com.phinix.middleware.config.MiddlewareProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

@Component
public class JSerialCommConnectionFactory implements SerialConnectionFactory {
    private final MiddlewareProperties properties;
    public JSerialCommConnectionFactory(MiddlewareProperties properties) { this.properties = properties; }

    @Override public List<PortInfo> ports() {
        return Arrays.stream(SerialPort.getCommPorts()).map(p -> new PortInfo(p.getSystemPortName(), p.getDescriptivePortName())).toList();
    }
    @Override public SerialConnection open() throws IOException {
        var settings = properties.serial();
        if (settings.port() == null || settings.port().isBlank()) throw new IOException("SERIAL_PORT is not configured");
        int parity = switch (settings.parity().toUpperCase()) {
            case "NONE" -> SerialPort.NO_PARITY; case "ODD" -> SerialPort.ODD_PARITY; case "EVEN" -> SerialPort.EVEN_PARITY;
            default -> throw new IllegalArgumentException("Serial parity must be NONE, ODD or EVEN");
        };
        int flow = switch (settings.flowControl().toUpperCase()) {
            case "NONE" -> SerialPort.FLOW_CONTROL_DISABLED;
            case "RTS_CTS" -> SerialPort.FLOW_CONTROL_RTS_ENABLED | SerialPort.FLOW_CONTROL_CTS_ENABLED;
            default -> throw new IllegalArgumentException("Serial flow control must be NONE or RTS_CTS");
        };
        SerialPort port = SerialPort.getCommPort(settings.port());
        port.setComPortParameters(settings.baudRate(), settings.dataBits(), settings.stopBits() == 1 ? SerialPort.ONE_STOP_BIT : SerialPort.TWO_STOP_BITS, parity);
        port.setFlowControl(flow);
        port.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING | SerialPort.TIMEOUT_WRITE_BLOCKING, 100, 2000);
        if (!port.openPort()) throw new IOException("Unable to open configured serial port");
        return new SerialConnection() {
            @Override public int read(Duration timeout) throws IOException {
                long deadline = System.nanoTime() + timeout.toNanos();
                byte[] buffer = new byte[1];
                do {
                    int read = port.readBytes(buffer, 1);
                    if (read < 0 || !port.isOpen()) throw new IOException("Serial port disconnected");
                    if (read == 1) return buffer[0] & 0xff;
                } while (System.nanoTime() < deadline);
                return -1;
            }
            @Override public void write(byte[] bytes) throws IOException {
                if (!port.isOpen() || port.writeBytes(bytes, bytes.length) != bytes.length)
                    throw new IOException("Incomplete serial write");
            }
            @Override public boolean isOpen() { return port.isOpen(); }
            @Override public void close() { port.closePort(); }
        };
    }
}
