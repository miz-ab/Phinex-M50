package com.phinix.middleware.astm;

import com.phinix.middleware.config.MiddlewareProperties;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.*;

import static com.phinix.middleware.astm.AstmControl.*;

/**
 * A single-threaded, half-duplex ASTM actor. Serial byte boundaries are unrelated to frame boundaries.
 * Time values supplied by the caller are monotonic milliseconds, never wall-clock timestamps.
 */
public final class AstmSession {
    public enum State { IDLE, RECEIVING, WAIT_ENQ_ACK, WAIT_FRAME_ACK, WAIT_BUSY, CONTENTION }
    public record Outbound(String token, String text) {}
    @FunctionalInterface public interface Writer { void write(byte[] bytes) throws IOException; }
    public interface Completion {
        void acknowledged(Outbound outbound);
        void failed(Outbound outbound, String reason);
    }
    private final MiddlewareProperties.Astm settings;
    private final ReceiveJournal journal;
    private final Writer writer;
    private final Completion completion;
    private final AstmFrameCodec codec = new AstmFrameCodec();
    private State state = State.IDLE;
    private Outbound outbound;
    private List<byte[]> outgoingFrames = List.of();
    private int outgoingIndex, frameAttempts, establishmentAttempts;
    private long deadline, outboundNotBefore;
    private UUID receiveId;
    private int ordinal, expectedNumber = 1, badFrames;
    private byte[] lastAccepted;
    private final StringBuilder incomingText = new StringBuilder();
    private final ByteArrayOutputStream collecting = new ByteArrayOutputStream();

    public AstmSession(MiddlewareProperties.Astm settings, ReceiveJournal journal, Writer writer, Completion completion) {
        this.settings = settings; this.journal = journal; this.writer = writer; this.completion = completion;
    }
    public State state() { return state; }
    public boolean canOffer(long now) { return state == State.IDLE && outbound == null && now >= outboundNotBefore; }
    public boolean hasOutbound() { return outbound != null; }

    public void offer(Outbound next, long now) throws IOException {
        if (!canOffer(now)) throw new IllegalStateException("Serial actor already owns a session");
        List<byte[]> frames = codec.frames(next.text(), settings.frameTextBytes(), settings.packedFrames());
        outbound = next;
        outgoingFrames = frames;
        outgoingIndex = 0;
        establishmentAttempts = 0;
        establish(now);
    }

    public void accept(int value, long now) throws IOException {
        if (state == State.RECEIVING) { receive(value, now); return; }
        if (value == ENQ) {
            if (state == State.WAIT_ENQ_ACK) {
                // The instrument has priority. Wait for its repeated ENQ (not an ACK to ours).
                state = State.CONTENTION;
                outboundNotBefore = now + settings.contentionBackoff().toMillis();
                deadline = outboundNotBefore;
            } else if (state == State.IDLE || state == State.CONTENTION || state == State.WAIT_BUSY) {
                beginReceive(now);
            } else control(NAK);
            return;
        }
        if (state == State.WAIT_ENQ_ACK) {
            if (value == ACK) { frameAttempts = 0; sendFrame(now); }
            else if (value == NAK) {
                if (establishmentAttempts >= settings.maxFrameAttempts()) abortOutbound("Peer remained busy during establishment", true);
                else { state = State.WAIT_BUSY; deadline = now + settings.busyBackoff().toMillis(); }
            } else if (value == EOT) abortOutbound("Peer ended establishment", false);
        } else if (state == State.WAIT_FRAME_ACK) {
            if (value == ACK) {
                outgoingIndex++;
                if (outgoingIndex == outgoingFrames.size()) {
                    control(EOT);
                    Outbound completed = outbound;
                    clearOutbound();
                    state = State.IDLE;
                    completion.acknowledged(completed);
                } else { frameAttempts = 0; sendFrame(now); }
            } else if (value == NAK) {
                if (frameAttempts >= settings.maxFrameAttempts()) abortOutbound("ASTM frame retry limit reached", true);
                else sendFrame(now);
            } else if (value == EOT) abortOutbound("Peer interrupted transfer; whole message requires retry", false);
        } else if (state == State.IDLE && value == STX) control(NAK);
    }

    public void tick(long now) throws IOException {
        if (state == State.RECEIVING && now >= deadline) {
            endReceive(false, "Receive timeout; partial frames retained");
        } else if ((state == State.WAIT_ENQ_ACK || state == State.WAIT_FRAME_ACK) && now >= deadline) {
            // A sender timeout terminates this session; the durable queue retries the whole message.
            abortOutbound("ASTM acknowledgment timeout; remote receipt may be uncertain", true);
        } else if (state == State.WAIT_BUSY && now >= deadline) {
            establish(now);
        } else if (state == State.CONTENTION && now >= deadline) {
            state = State.IDLE;
        }
        if (state == State.IDLE && outbound != null && now >= outboundNotBefore) {
            outgoingIndex = 0;
            establishmentAttempts = 0;
            establish(now);
        }
    }

    public void disconnected(String reason) {
        try { if (receiveId != null) endReceive(false, reason); }
        finally {
            Outbound pending = outbound;
            clearOutbound();
            state = State.IDLE;
            collecting.reset();
            if (pending != null) completion.failed(pending, reason);
        }
    }

    private void establish(long now) throws IOException {
        establishmentAttempts++;
        state = State.WAIT_ENQ_ACK;
        deadline = now + settings.ackTimeout().toMillis();
        control(ENQ);
    }
    private void sendFrame(long now) throws IOException {
        frameAttempts++;
        state = State.WAIT_FRAME_ACK;
        deadline = now + settings.ackTimeout().toMillis();
        writer.write(outgoingFrames.get(outgoingIndex));
    }
    private void abortOutbound(String reason, boolean sendEot) throws IOException {
        Outbound failed = outbound;
        clearOutbound();
        state = State.IDLE;
        try { if (sendEot) control(EOT); }
        finally { if (failed != null) completion.failed(failed, reason); }
    }
    private void clearOutbound() { outbound = null; outgoingFrames = List.of(); outgoingIndex = 0; }

    private void beginReceive(long now) throws IOException {
        try { receiveId = journal.begin(); }
        catch (RuntimeException unavailable) { control(NAK); return; }
        ordinal = 0; expectedNumber = 1; badFrames = 0; lastAccepted = null;
        incomingText.setLength(0); collecting.reset();
        state = State.RECEIVING;
        deadline = now + settings.receiveTimeout().toMillis();
        control(ACK);
    }
    private void receive(int value, long now) throws IOException {
        deadline = now + settings.receiveTimeout().toMillis();
        if (value == EOT) {
            endReceive(incomingText.isEmpty() && collecting.size() == 0, "Peer ended transmission");
            return;
        }
        if (value == ENQ && collecting.size() == 0) { control(ACK); return; }
        if (value == STX) {
            // A new STX also resynchronizes after a malformed/truncated frame.
            collecting.reset(); collecting.write(STX); return;
        }
        if (collecting.size() == 0) return;
        collecting.write(value);
        if (collecting.size() > settings.frameTextBytes() + 7) { rejectFrame(); return; }
        if (value != LF || collecting.size() < 7) return;
        byte[] wire = collecting.toByteArray();
        // CRLF may occur inside a logical record stream. It is a frame ending only
        // when preceded by ETB/ETX and the two checksum characters.
        if (wire[wire.length - 5] != ETX && wire[wire.length - 5] != ETB) return;
        collecting.reset();
        AstmFrameCodec.Frame frame;
        try { frame = codec.decode(wire, settings.frameTextBytes()); }
        catch (IllegalArgumentException invalid) { rejectFrame(); return; }
        if (lastAccepted != null && Arrays.equals(lastAccepted, wire)) {
            // Lost ACK: the exact preceding frame is acknowledged without appending twice.
            control(ACK); return;
        }
        if (frame.number() != expectedNumber || incomingText.length() + frame.text().length() > settings.maxMessageBytes()) {
            rejectFrame(); return;
        }
        String candidate = incomingText + frame.text();
        boolean complete = frame.last() && hasTerminator(candidate);
        try {
            journal.append(receiveId, ordinal + 1, frame, complete ? candidate : null);
        } catch (RuntimeException storageFailure) {
            // Never ACK bytes which failed their durable transaction.
            rejectFrame(); return;
        }
        ordinal++; expectedNumber = (expectedNumber + 1) % 8;
        lastAccepted = wire; badFrames = 0;
        incomingText.setLength(0);
        if (!complete) incomingText.append(candidate);
        control(ACK);
    }
    private void rejectFrame() throws IOException {
        collecting.reset();
        control(NAK);
        if (++badFrames >= settings.maxFrameAttempts()) endReceive(false, "Invalid frame retry limit reached");
    }
    private void endReceive(boolean complete, String detail) {
        UUID ended = receiveId;
        receiveId = null;
        state = State.IDLE;
        incomingText.setLength(0); collecting.reset(); lastAccepted = null;
        if (ended != null) journal.end(ended, complete, detail);
    }
    private static boolean hasTerminator(String candidate) {
        String normalized = candidate.replace("\r\n", "\r");
        if (!normalized.startsWith("H") || normalized.length() < 5 || !normalized.endsWith("\r")) return false;
        int previous = normalized.lastIndexOf('\r', normalized.length() - 2);
        String last = normalized.substring(previous + 1, normalized.length() - 1);
        return last.length() > 1 && last.charAt(0) == 'L' && last.charAt(1) == normalized.charAt(1);
    }
    private void control(int value) throws IOException { writer.write(new byte[]{(byte) value}); }
}
