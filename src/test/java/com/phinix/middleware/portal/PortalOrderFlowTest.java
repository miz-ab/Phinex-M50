package com.phinix.middleware.portal;

import com.phinix.middleware.MiddlewareApplication;
import com.phinix.middleware.astm.AstmFrameCodec;
import com.phinix.middleware.queue.QueueModels.Channel;
import com.phinix.middleware.queue.QueueModels.Status;
import com.phinix.middleware.queue.QueueStore;
import com.phinix.middleware.delivery.HttpDeliveryWorker;
import com.phinix.middleware.results.ResultProcessingWorker;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class PortalOrderFlowTest {
    @Test void persistsOrderAndAnswersOnlyExactQueryAfterMapping() {
        try (var app = new SpringApplicationBuilder(MiddlewareApplication.class).profiles("test")
                .web(WebApplicationType.NONE).run(
                        "--spring.datasource.url=jdbc:h2:mem:portal-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
                        "--middleware.serial.enabled=false", "--middleware.portal-query.poll-millis=600000",
                        "--middleware.processing.poll-millis=600000", "--middleware.audit.enabled=false",
                        "--middleware.delivery.results-url=http://127.0.0.1:1/results",
                        "--middleware.delivery.queries-url=", "--middleware.delivery.poll-millis=600000",
                        "--spring.main.banner-mode=off", "--logging.level.root=OFF")) {
            var service = app.getBean(PortalOrderService.class);
            var queue = app.getBean(QueueStore.class);
            var processor = app.getBean(ResultProcessingWorker.class);
            var jdbc = app.getBean(JdbcTemplate.class);
            String accession = "BA3480OMTUX", testId = "246abc27-53ad-4b6a-9686-a977d404dd2d";
            String visitId = "15459c20-f794-11f1-ae4d-477e27f00c98";
            var payload = Map.<String,Object>of(
                    "visitInfo", Map.of("uuid", visitId, "webSampleId", accession),
                    "patientInfo", Map.of("webPatientId", "IYUA01C9TEE2", "webFirstName", "NEBIYU",
                            "webMiddleName", "ESEBWEN", "webAgeOrDateOfBirth", "20150101120000", "webSex", "MALE", "webSampleId", accession),
                    "panelArray", List.of(Map.of("test_id", testId, "visitUuid", visitId,
                            "orderPatientId", "IYUA01C9TEE2", "webSampleId", accession,
                            "webPanelName", "Culture Body Fluid", "webStat", "0", "phlebotomyCollectedAt", "2026-12-14 11:04:03")));
            var receipt = service.accept(payload);
            assertThat(receipt.status()).isEqualTo("PENDING_MAPPING");
            assertThat(receipt.missingMappings()).containsExactly(testId);
            assertThat(service.accept(payload).duplicate()).isTrue();
            assertThat(jdbc.queryForObject("SELECT raw_json FROM portal_order WHERE id=?", String.class, visitId)).contains("Culture Body Fluid");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM portal_order_panel WHERE portal_order_id=?", Integer.class, visitId)).isEqualTo(1);
            UUID wrong = receive(queue, processor, "BA3490QEVOI");
            assertThat(service.respondOne()).isFalse();
            assertThat(queue.inbox(wrong).responseOrderId()).isNull();
            app.getBean(HttpDeliveryWorker.class).poll();
            assertThat(queue.jobFor(Channel.HTTP, wrong.toString()).status()).isEqualTo(Status.HANDLED_LOCALLY);
            service.configure(testId, new PortalOrderService.Mapping(testId, "VERIFIED_CODE", "FLUID", null));
            assertThat(service.receipt(visitId, false).status()).isEqualTo("READY");
            assertThat(service.respondOne()).isFalse();
            String fakeId = "33333333-3333-4333-8333-333333333333";
            String fakeAccession = "BA3490TST01";
            var fakePayload = Map.<String,Object>of(
                    "visitInfo", Map.of("uuid", fakeId, "webSampleId", fakeAccession),
                    "patientInfo", Map.of("webPatientId", "TEST-PAT", "webFirstName", "TEST", "webSampleId", fakeAccession),
                    "panelArray", List.of(Map.of("test_id", testId, "webSampleId", fakeAccession)));
            assertThat(service.acceptTest(fakePayload).testOrder()).isTrue();
            assertThat(service.receipt(fakeId, false).transmissionEnabled()).isFalse();
            UUID fakeQuery = receive(queue, processor, fakeAccession);
            assertThat(service.lookup(fakeAccession).status()).isEqualTo("TEST_ISOLATED");
            assertThat(service.respondOne()).isFalse();
            assertThat(queue.inbox(fakeQuery).responseOrderId()).isNull();
            UUID matching = receive(queue, processor, accession);
            assertThat(service.respondOne()).isTrue();
            assertThat(service.respondOne()).isFalse();
            var order = queue.order(queue.inbox(matching).responseOrderId());
            assertThat(order.rawAstm()).contains("IYUA01C9TEE2", "ESEBWEN^NEBIYU", accession,
                    "VERIFIED_CODE", "FLUID", "L|1|F\r");
            assertThat(service.receipt(visitId, false).orderProcessed()).isFalse();
            var job = queue.claim(Channel.SERIAL).orElseThrow();
            queue.succeed(job, null);
            assertThat(service.receipt(visitId, false).orderProcessed()).isTrue();
            assertThat(jdbc.queryForObject("SELECT status FROM portal_order_response WHERE query_message_id=?",
                    String.class, matching.toString())).isEqualTo("TRANSPORT_ACKNOWLEDGED");
            assertThat(service.setTestTransmission(fakeId, fakeAccession, true).transmissionEnabled()).isTrue();
            assertThat(service.respondOne()).isTrue();
            assertThat(queue.inbox(fakeQuery).responseOrderId()).isNotNull();
        }
    }
    private UUID receive(QueueStore queue, ResultProcessingWorker processor, String accession) {
        String raw = "H|\\^&|||BD EpiCenter\rQ|1|^" + accession + "|||R\rL|1|N\r";
        UUID session = queue.begin();
        var codec = new AstmFrameCodec();
        queue.append(session, 1, codec.decode(codec.encode(1, raw, true), 240), raw);
        queue.end(session, true, null);
        assertThat(processor.processOne()).isTrue();
        return UUID.fromString(queue.jobs(Channel.HTTP, 100).stream()
                .filter(job -> queue.inbox(UUID.fromString(job.messageId())).rawAstm().equals(raw))
                .findFirst().orElseThrow().messageId());
    }
}
