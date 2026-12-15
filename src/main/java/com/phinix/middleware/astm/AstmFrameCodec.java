package com.phinix.middleware.astm;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.phinix.middleware.astm.AstmControl.*;

/** ASTM E1381 frame: STX FN TEXT ETB/ETX CHECKSUM(two hex digits) CR LF. */
public final class AstmFrameCodec {
    public record Frame(int number, String text, boolean last, byte[] wire) {}

    public byte[] encode(int number, String text, boolean last) {
        if (number < 0 || number > 7) throw new IllegalArgumentException("Frame number must be 0..7");
        byte[] payload = ascii(text);
        if (payload.length > 240) throw new IllegalArgumentException("ASTM frame text exceeds 240 bytes");
        var out = new ByteArrayOutputStream();
        out.write(STX);
        out.write('0' + number);
        out.writeBytes(payload);
        out.write(last ? ETX : ETB);
        byte[] partial = out.toByteArray();
        int checksum = 0;
        // STX excluded; FN through ETB/ETX included.
        for (int i = 1; i < partial.length; i++) checksum = (checksum + (partial[i] & 0xff)) & 0xff;
        out.writeBytes(String.format("%02X", checksum).getBytes(StandardCharsets.US_ASCII));
        out.write(CR);
        out.write(LF);
        return out.toByteArray();
    }

    public Frame decode(byte[] bytes, int maxTextBytes) {
        if (bytes.length < 7 || bytes.length > maxTextBytes + 7 || bytes[0] != STX
                || bytes[bytes.length - 2] != CR || bytes[bytes.length - 1] != LF)
            throw new IllegalArgumentException("Invalid ASTM frame boundaries/length");
        int number = bytes[1] - '0';
        int marker = bytes[bytes.length - 5];
        if (number < 0 || number > 7 || (marker != ETX && marker != ETB))
            throw new IllegalArgumentException("Invalid ASTM frame number/marker");
        int high = Character.digit((char) bytes[bytes.length - 4], 16);
        int low = Character.digit((char) bytes[bytes.length - 3], 16);
        if (high < 0 || low < 0) throw new IllegalArgumentException("Invalid checksum characters");
        int checksum = 0;
        for (int i = 1; i <= bytes.length - 5; i++) checksum = (checksum + (bytes[i] & 0xff)) & 0xff;
        if (checksum != high * 16 + low) throw new IllegalArgumentException("ASTM checksum mismatch");
        byte[] payload = Arrays.copyOfRange(bytes, 2, bytes.length - 5);
        String text = new String(payload, StandardCharsets.US_ASCII);
        if (!Arrays.equals(payload, ascii(text))) throw new IllegalArgumentException("Non-ASCII ASTM text");
        return new Frame(number, text, marker == ETX, bytes.clone());
    }

    public List<byte[]> frames(String message, int limit, boolean packed) {
        if (limit < 1 || limit > 240) throw new IllegalArgumentException("Invalid frame text limit");
        ascii(message);
        if (message.isEmpty()) throw new IllegalArgumentException("Empty ASTM message");
        List<String> chunks = new ArrayList<>();
        if (packed) {
            for (int i = 0; i < message.length(); i += limit)
                chunks.add(message.substring(i, Math.min(i + limit, message.length())));
        } else {
            // Unpacked frames never combine records; a long record still spans frames.
            int offset = 0;
            while (offset < message.length()) {
                int end = message.indexOf('\r', offset);
                end = end < 0 ? message.length() : end + 1;
                if (end < message.length() && message.charAt(end) == '\n') end++;
                for (int i = offset; i < end; i += limit)
                    chunks.add(message.substring(i, Math.min(i + limit, end)));
                offset = end;
            }
        }
        List<byte[]> frames = new ArrayList<>();
        for (int i = 0; i < chunks.size(); i++) frames.add(encode((i + 1) % 8, chunks.get(i), i == chunks.size() - 1));
        return List.copyOf(frames);
    }

    private static byte[] ascii(String text) {
        for (char c : text.toCharArray()) {
            if ((c < 32 && c != CR && c != LF) || c > 126)
                throw new IllegalArgumentException("ASTM text must use printable ASCII, CR or LF");
        }
        return text.getBytes(StandardCharsets.US_ASCII);
    }
}
