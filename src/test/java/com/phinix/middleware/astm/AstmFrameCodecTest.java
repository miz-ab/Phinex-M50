package com.phinix.middleware.astm;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class AstmFrameCodecTest {
    private final AstmFrameCodec codec = new AstmFrameCodec();
    @Test void knownChecksumVectorExcludesStxAndIncludesEtx() {
        byte[] wire = codec.encode(1, "H|\\^&\r", true);
        assertThat(wire).isEqualTo("\u00021H|\\^&\r\u0003E5\r\n".getBytes(StandardCharsets.US_ASCII));
        assertThat(codec.decode(wire, 240).text()).isEqualTo("H|\\^&\r");
    }
    @Test void rejectsCorruptionAndNonAsciiInsteadOfReplacingCharacters() {
        byte[] wire = codec.encode(1, "H|\\^&\r", true);
        wire[3] = '!';
        assertThatThrownBy(() -> codec.decode(wire, 240)).hasMessageContaining("checksum");
        assertThatThrownBy(() -> codec.encode(1, "P|1|Jöhn\r", true)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void packedFramesSplitAt240AndRollSequenceThroughZero() {
        String message = "H|\\^&\r" + "A".repeat(2300) + "\rL|1|N\r";
        List<byte[]> frames = codec.frames(message, 240, true);
        assertThat(frames).hasSize(10);
        assertThat(frames.get(7)[1]).isEqualTo((byte) '0');
        assertThat(frames.get(8)[1]).isEqualTo((byte) '1');
        StringBuilder rebuilt = new StringBuilder();
        for (int i = 0; i < frames.size(); i++) {
            var frame = codec.decode(frames.get(i), 240);
            assertThat(frame.last()).isEqualTo(i == frames.size() - 1);
            rebuilt.append(frame.text());
        }
        assertThat(rebuilt.toString()).isEqualTo(message);
    }
    @Test void unpackedFramesKeepRecordsSeparateAndSplitLongRecord() {
        var frames = codec.frames("H|\\^&\rP|1|" + "A".repeat(300) + "\rL|1|N\r", 240, false);
        assertThat(frames).hasSize(4);
        assertThat(codec.decode(frames.getFirst(), 240).text()).isEqualTo("H|\\^&\r");
        assertThat(codec.decode(frames.getLast(), 240).text()).isEqualTo("L|1|N\r");
    }
}
