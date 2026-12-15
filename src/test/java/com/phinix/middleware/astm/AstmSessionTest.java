package com.phinix.middleware.astm;

import com.phinix.middleware.TestSettings;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.util.*;
import static com.phinix.middleware.astm.AstmControl.*;
import static org.assertj.core.api.Assertions.*;

class AstmSessionTest {
    private final AstmFrameCodec codec = new AstmFrameCodec();
    private final Journal journal = new Journal();
    private final List<byte[]> writes = new ArrayList<>();
    private final List<String> outcomes = new ArrayList<>();
    private final AstmSession session = new AstmSession(TestSettings.properties().astm(), journal, writes::add,
            new AstmSession.Completion() {
                public void acknowledged(AstmSession.Outbound value) { outcomes.add("ACK:" + value.token()); }
                public void failed(AstmSession.Outbound value, String reason) { outcomes.add("FAIL:" + value.token()); }
            });
    private long now = 0;
    private void receive(byte[] bytes) throws IOException { for (byte value : bytes) session.accept(value & 0xff, ++now); }
    private void control(int value) throws IOException { session.accept(value, ++now); }
    private void assertLastControl(int expected) { assertThat(writes.getLast()).containsExactly((byte) expected); }

    @Test void receivesFragmentedPackedMessageAndSuppressesRetransmittedFrame() throws Exception {
        String raw = TestSettings.result("ACC1");
        control(ENQ); assertLastControl(ACK);
        var frames = codec.frames(raw, 240, true);
        for (byte[] frame : frames) { receive(frame); assertLastControl(ACK); receive(frame); assertLastControl(ACK); }
        control(EOT);
        assertThat(journal.frames).hasSize(frames.size());
        assertThat(journal.messages).containsExactly(raw);
        assertThat(journal.complete).isTrue();
        assertThat(session.state()).isEqualTo(AstmSession.State.IDLE);
    }
    @Test void doesNotAckUncommittedFramesAndAcceptsTheirRetry() throws Exception {
        control(ENQ);
        byte[] frame = codec.encode(1, "H|\\^&\rL|1|N\r", true);
        journal.failNext = true;
        receive(frame); assertLastControl(NAK);
        assertThat(journal.frames).isEmpty();
        receive(frame); assertLastControl(ACK);
        assertThat(journal.messages).hasSize(1);
    }
    @Test void rejectsBadChecksumAndOutOfSequenceFrameWithoutPublishing() throws Exception {
        control(ENQ);
        byte[] bad = codec.encode(1, "H|\\^&\rL|1|N\r", true);
        bad[4] = '!';
        receive(bad); assertLastControl(NAK);
        receive(codec.encode(2, "H|\\^&\rL|1|N\r", true)); assertLastControl(NAK);
        assertThat(journal.messages).isEmpty();
        receive(codec.encode(1, "H|\\^&\rL|1|N\r", true)); assertLastControl(ACK);
    }
    @Test void incompleteSessionIsRetainedWithoutPublishingOnTimeoutOrEot() throws Exception {
        control(ENQ); receive(codec.encode(1, "H|\\^&\rP|1\r", false));
        session.tick(now + 1001);
        assertThat(journal.messages).isEmpty(); assertThat(journal.complete).isFalse();
        control(ENQ); receive(codec.encode(1, "H|\\^&\rP|1\r", true)); control(EOT);
        assertThat(journal.messages).isEmpty(); assertThat(journal.complete).isFalse();
    }
    @Test void supportsCrLfRecordsInsideFrameAndUnpackedRecordEtxVariants() throws Exception {
        control(ENQ);
        receive(codec.encode(1, "H|\\^&\r\nP|1\r\n", true));
        assertLastControl(ACK); assertThat(journal.messages).isEmpty();
        receive(codec.encode(2, "L|1|N\r\n", true));
        assertLastControl(ACK);
        assertThat(journal.messages).containsExactly("H|\\^&\r\nP|1\r\nL|1|N\r\n");
    }
    @Test void sendsOnlyAfterEnqAckAndWaitsForEveryFrameAck() throws Exception {
        String raw = TestSettings.result("ACC2");
        var expected = codec.frames(raw, 240, true);
        session.offer(new AstmSession.Outbound("order", raw), ++now); assertLastControl(ENQ);
        for (byte[] frame : expected) { control(ACK); assertThat(writes.getLast()).isEqualTo(frame); }
        assertThat(outcomes).isEmpty();
        control(ACK); assertLastControl(EOT);
        assertThat(outcomes).containsExactly("ACK:order");
    }
    @Test void retriesSameFrameOnNakAndTerminatesOnRetryExhaustion() throws Exception {
        session.offer(new AstmSession.Outbound("order", "H|\\^&\rL|1|N\r"), ++now);
        control(ACK); byte[] original = writes.getLast();
        control(NAK); assertThat(writes.getLast()).isEqualTo(original);
        control(NAK); assertThat(writes.getLast()).isEqualTo(original);
        control(NAK); assertLastControl(EOT);
        assertThat(outcomes).containsExactly("FAIL:order");
    }
    @Test void busyPeerUsesBackoffRatherThanSpinning() throws Exception {
        session.offer(new AstmSession.Outbound("order", "H|\\^&\rL|1|N\r"), ++now);
        control(NAK); int count = writes.size();
        session.tick(now + 199); assertThat(writes).hasSize(count);
        session.tick(now + 200); assertLastControl(ENQ); assertThat(writes).hasSize(count + 1);
    }
    @Test void yieldsContentionToEpicenterAndResumesQueuedWholeMessageLater() throws Exception {
        session.offer(new AstmSession.Outbound("order", "H|\\^&\rL|1|N\r"), ++now);
        control(ENQ); assertThat(session.state()).isEqualTo(AstmSession.State.CONTENTION);
        control(ENQ); assertLastControl(ACK);
        receive(codec.encode(1, "H|\\^&\rL|1|N\r", true)); control(EOT);
        assertThat(journal.messages).hasSize(1);
        session.tick(100); assertThat(session.state()).isEqualTo(AstmSession.State.IDLE);
        session.tick(500); assertLastControl(ENQ);
        control(ACK); control(ACK);
        assertThat(outcomes).containsExactly("ACK:order");
    }
    @Test void ackTimeoutAndDisconnectNeverReportSuccess() throws Exception {
        session.offer(new AstmSession.Outbound("timeout", "H|\\^&\rL|1|N\r"), ++now);
        session.tick(now + 101); assertLastControl(EOT);
        session.offer(new AstmSession.Outbound("disconnect", "H|\\^&\rL|1|N\r"), now + 102);
        session.disconnected("Cable removed");
        assertThat(outcomes).containsExactly("FAIL:timeout", "FAIL:disconnect");
    }
    private static class Journal implements ReceiveJournal {
        List<AstmFrameCodec.Frame> frames = new ArrayList<>();
        List<String> messages = new ArrayList<>();
        boolean failNext, complete;
        public UUID begin() { return UUID.randomUUID(); }
        public void append(UUID session, int ordinal, AstmFrameCodec.Frame frame, String message) {
            if (failNext) { failNext = false; throw new IllegalStateException("Simulated disk failure"); }
            frames.add(frame); if (message != null) messages.add(message);
        }
        public void end(UUID session, boolean complete, String detail) { this.complete = complete; }
    }
}
