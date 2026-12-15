package com.phinix.middleware.astm;

import java.util.UUID;

/** Methods must complete durable transactions before returning to the serial protocol actor. */
public interface ReceiveJournal {
    UUID begin();
    void append(UUID sessionId, int ordinal, AstmFrameCodec.Frame frame, String completeMessage);
    void end(UUID sessionId, boolean complete, String detail);
}
