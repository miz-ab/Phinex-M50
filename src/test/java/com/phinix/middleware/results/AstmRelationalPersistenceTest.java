package com.phinix.middleware.results;

import com.phinix.middleware.MiddlewareApplication;
import com.phinix.middleware.TestSettings;
import com.phinix.middleware.astm.AstmFrameCodec;
import com.phinix.middleware.queue.QueueModels.*;
import com.phinix.middleware.queue.QueueStore;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

class AstmRelationalPersistenceTest {
    @Test void projectsResultQueryAndReprocessingIntoLinkedRows() {
        try (var application = new SpringApplicationBuilder(MiddlewareApplication.class).profiles("test")
                .web(WebApplicationType.NONE).run(
                        "--spring.datasource.url=jdbc:h2:mem:relational-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
                        "--middleware.serial.enabled=false", "--middleware.processing.poll-millis=600000",
                        "--middleware.delivery.results-url=", "--middleware.delivery.queries-url=",
                        "--middleware.audit.enabled=false", "--spring.main.banner-mode=off", "--logging.level.root=OFF")) {
            QueueStore queue = application.getBean(QueueStore.class);
            ResultProcessingWorker worker = application.getBean(ResultProcessingWorker.class);
            RelationalResultReader reader = application.getBean(RelationalResultReader.class);
            JdbcTemplate jdbc = application.getBean(JdbcTemplate.class);

            String raw = TestSettings.result("REL-ACC")
                    .replace("P|1||PAT123||Example Patient\r",
                            "P|1||PAT123||Doe^Jane||19800101|F||12 Main St^Addis Ababa^AA^1000^ET||0911000000\r")
                    .replace("PHOENIX^^^1^A01\r", "PHOENIX^^^1^A01|99^SUPPLEMENTAL\r");
            UUID resultId = append(queue, raw);
            assertThat(queue.inbox(resultId).relationalState()).isEqualTo(ProcessingState.PENDING);
            assertThat(worker.processOne()).isTrue();
            assertThat(queue.inbox(resultId).relationalState()).isEqualTo(ProcessingState.READY);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM astm_patient WHERE message_id=?", Integer.class, resultId.toString())).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM astm_order WHERE message_id=?", Integer.class, resultId.toString())).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM astm_result WHERE message_id=?", Integer.class, resultId.toString())).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM astm_comment WHERE message_id=?", Integer.class, resultId.toString())).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT phone_number FROM astm_patient WHERE message_id=?", String.class, resultId.toString()))
                    .isEqualTo("0911000000");
            assertThat(jdbc.queryForObject("SELECT street_address FROM astm_patient WHERE message_id=?", String.class, resultId.toString()))
                    .isEqualTo("12 Main St");
            assertThat(jdbc.queryForObject("SELECT additional_result_1 FROM astm_result WHERE message_id=?", String.class, resultId.toString()))
                    .isEqualTo("SUPPLEMENTAL");
            assertThat(jdbc.queryForObject("""
                    SELECT r.result_value FROM astm_result r
                    JOIN astm_order o ON o.id=r.order_row_id
                    JOIN astm_patient p ON p.id=o.patient_row_id
                    WHERE p.patient_id='PAT123' AND o.accession='REL-ACC' AND r.result_type='AST_MIC'
                    """, String.class)).isEqualTo("<=4");
            assertThat(jdbc.queryForObject("SELECT comment_text FROM astm_comment WHERE message_id=?", String.class, resultId.toString()))
                    .isEqualTo("Review retained comment");
            assertThat(reader.read(queue.inbox(resultId)).patients().getFirst().orders().getFirst()
                    .results().getFirst().value()).isEqualTo("<=4");
            jdbc.update("UPDATE astm_result SET result_value='8' WHERE message_id=?", resultId.toString());
            assertThat(reader.read(queue.inbox(resultId)).patients().getFirst().orders().getFirst()
                    .results().getFirst().value()).isEqualTo("8");
            jdbc.update("UPDATE astm_result SET result_value='<=4' WHERE message_id=?", resultId.toString());

            String queryRaw = "H|\\^&|||BD EpiCenter\rQ|1|^REL-ACC|||R\rL|1|N\r";
            UUID queryId = append(queue, queryRaw);
            assertThat(worker.processOne()).isTrue();
            assertThat(jdbc.queryForObject("SELECT starting_accession FROM astm_query WHERE message_id=?", String.class, queryId.toString()))
                    .isEqualTo("REL-ACC");
            assertThat(reader.read(queue.inbox(queryId)).queries().getFirst().accession()).isEqualTo("REL-ACC");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM astm_patient WHERE message_id=?", Integer.class, queryId.toString()))
                    .isZero();

            queue.requeue(queue.jobFor(Channel.HTTP, resultId.toString()).id(), false);
            assertThat(queue.inbox(resultId).relationalState()).isEqualTo(ProcessingState.PENDING);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM astm_result WHERE message_id=?", Integer.class, resultId.toString())).isZero();
            assertThat(worker.processOne()).isTrue();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM astm_result WHERE message_id=?", Integer.class, resultId.toString())).isEqualTo(1);

            // A V3 migration leaves preexisting READY messages pending for projection only.
            jdbc.update("UPDATE inbox_message SET relational_state='PENDING' WHERE id=?", resultId.toString());
            assertThat(worker.projectOne()).isTrue();
            assertThat(queue.inbox(resultId).relationalState()).isEqualTo(ProcessingState.READY);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM astm_result WHERE message_id=?", Integer.class, resultId.toString())).isEqualTo(1);
        }
    }

    private static UUID append(QueueStore queue, String raw) {
        AstmFrameCodec codec = new AstmFrameCodec();
        var frame = codec.decode(codec.encode(1, "H|\\^&\rL|1|N\r", true), 240);
        queue.append(queue.begin(), 1, frame, raw);
        return UUID.fromString(queue.jobs(Channel.HTTP, 1).getFirst().messageId());
    }
}
