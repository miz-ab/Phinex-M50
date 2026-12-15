package com.phinix.middleware.results;

import com.phinix.middleware.TestSettings;
import com.phinix.middleware.astm.*;
import com.phinix.middleware.orders.*;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class EpicenterMappingTest {
    private final EpicenterFieldMap map = new EpicenterFieldMap(TestSettings.properties());
    private final EpicenterMessageParser parser = new EpicenterMessageParser(map);
    private final EpicenterOrderEncoder encoder = new EpicenterOrderEncoder(map, TestSettings.properties());

    @Test void preservesMicQualifiersInterpretationsCommentsAndRawFields() {
        String raw = TestSettings.result("ACC123");
        var message = parser.parse(raw);
        assertThat(message.patients().getFirst().patientId()).isEqualTo("PAT123");
        var order = message.patients().getFirst().orders().getFirst();
        assertThat(order.accession()).isEqualTo("ACC123");
        assertThat(order.isolate()).isEqualTo("1");
        assertThat(order.results().getFirst().value()).isEqualTo("<=4");
        assertThat(order.results().getFirst().finalInterpretation()).isEqualTo("S");
        assertThat(order.results().getFirst().completedAt()).isEqualTo("20261211115900");
        assertThat(order.results().getFirst().instrumentType()).isEqualTo("PHOENIX");
        assertThat(order.comments().getFirst().text()).isEqualTo("Review retained comment");
        assertThat(message.records()).extracting(AstmRecord::type).containsExactly("H", "P", "O", "R", "C", "L");
    }
    @Test void orderUsesEpicenterPatientPositionAndAllowsBlankConsumable() {
        var request = order("CASE1", "Example", null);
        String raw = encoder.encode(request);
        var parsed = parser.parse(raw);
        assertThat(raw).contains("P|1||PAT1||Example^First");
        assertThat(parsed.patients().getFirst().patientId()).isEqualTo("PAT1");
        assertThat(parsed.patients().getFirst().name()).isEqualTo("Example First");
        var order = parsed.patients().getFirst().orders().getFirst();
        assertThat(order.testCode()).isEqualTo("NMICID4");
        assertThat(order.consumableSequence()).isEmpty();
        assertThat(parsed.terminationCode()).isEqualTo("N");
    }
    @Test void installedFieldMapPositionsMatchPhotographs() {
        assertThat(map.specification()).containsEntry("patient-first-name", "P,6,1,2")
                .containsEntry("patient-last-name", "P,6,1,1")
                .containsEntry("accession", "O,3,1,1")
                .containsEntry("isolate", "O,3,1,2")
                .containsEntry("test-code", "O,5,1,4")
                .containsEntry("query-accession", "Q,3,1,2")
                .containsEntry("query-test-code", "Q,5,1,1")
                .containsEntry("result-data-1", "R,4,1,2")
                .containsEntry("result-data-8", "R,4,1,9")
                .containsEntry("preliminary-final", "R,9,1,1");
    }
    @Test void queryReplyUsesFAndRejectsDelimiterInjectionOrUnsupportedUnicode() {
        String raw = encoder.encode(order("CASE2", "Example", UUID.randomUUID()));
        assertThat(parser.parse(raw).terminationCode()).isEqualTo("F");
        assertThatThrownBy(() -> encoder.encode(order("CASE3", "Name\rL|1|N", null))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> encoder.encode(order("CASE4", "Jöhn", null))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void retainsMultiplePatientOrderResultGroupsAndIdDataWithoutInventingSir() {
        String raw = "H|\\^&\rP|1\rO|1|A^1||^^^ISOLATE RESULT\rR|1|^^^ID|^ECOLI^PROFILE^RM_ESBL|||||F\r"
                + "P|2||PAT2\rO|1|B||^^^NMICID4\rR|1|^^^AST_MIC^^AM|^>8^R|||||P\rL|1|N\r";
        var parsed = parser.parse(raw);
        assertThat(parsed.patients()).hasSize(2);
        var id = parsed.patients().getFirst().orders().getFirst();
        assertThat(id.isolateLevel()).isTrue();
        assertThat(id.results().getFirst().finalInterpretation()).isNull();
        assertThat(id.results().getFirst().resistanceMarkers()).containsExactly("RM_ESBL");
        assertThat(parsed.patients().get(1).orders().getFirst().results().getFirst().value()).isEqualTo(">8");
    }
    @Test void usesHeaderDelimitersAndPreservesQueriesWithoutAResult() {
        var parsed = parser.parse("H!~%&\rQ!1!%ACC1\rL!1!N\r");
        assertThat(parsed.queries().getFirst().accession()).isEqualTo("ACC1");
        assertThat(parsed.patients()).isEmpty();
        assertThatThrownBy(() -> parser.parse("H|\\^&\rR|1|^^^AST\rL|1|N\r"))
                .hasMessageContaining("parent order");
    }
    private OrderRequest order(String id, String name, UUID query) {
        return new OrderRequest(id, "ACC1", 1, null, new OrderRequest.Patient("PAT1", name, "First", LocalDate.of(1990,1,1), "M"),
                null, "BLOOD", null, List.of(new OrderRequest.Test("NMICID4", null, "R")), query);
    }
}
