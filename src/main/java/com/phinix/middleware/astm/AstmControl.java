package com.phinix.middleware.astm;

public final class AstmControl {
    public static final int STX = 0x02, ETX = 0x03, EOT = 0x04, ENQ = 0x05,
            ACK = 0x06, LF = 0x0a, CR = 0x0d, NAK = 0x15, ETB = 0x17;
    private AstmControl() {}
}
