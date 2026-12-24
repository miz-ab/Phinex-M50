package com.phinix.middleware.integration;

import com.phinix.middleware.TestSettings;
import com.phinix.middleware.astm.*;
import com.phinix.middleware.audit.TestAuditLog;
import com.phinix.middleware.queue.QueueModels.*;
import com.phinix.middleware.queue.QueueStore;
import com.phinix.middleware.serial.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static com.phinix.middleware.astm.AstmControl.*;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:gateway-tests;DB_CLOSE_DELAY=-1;WRITE_DELAY=0",
        "middleware.api-key=test-key", "middleware.serial.enabled=true", "middleware.serial.port=SIMULATED",
        "middleware.serial.reconnect-initial=20ms", "middleware.serial.reconnect-max=100ms",
        "middleware.astm.ack-timeout=2s", "middleware.astm.receive-timeout=3s",
        "middleware.astm.busy-backoff=100ms", "middleware.astm.contention-backoff=100ms",
        "middleware.delivery.poll-millis=50", "middleware.delivery.request-timeout=500ms",
        "middleware.queue.retry-initial=50ms", "middleware.queue.retry-max=100ms", "middleware.queue.lease=10s"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class GatewayIntegrationTest {
    private static final FakeFactory SERIAL = new FakeFactory();
    private static final List<Received> HTTP_RECEIVED = new CopyOnWriteArrayList<>();
    private static final AtomicInteger FAILURES = new AtomicInteger();
    private static final HttpServer DOWNSTREAM = startDownstream();
    private final AstmFrameCodec codec = new AstmFrameCodec();
    private final HttpClient client = HttpClient.newHttpClient();
    @Autowired QueueStore store;
    @Autowired JdbcTemplate jdbc;
    @Autowired Environment environment;
    @Autowired JsonMapper json;
    @Autowired SerialSupervisor supervisor;

    @TestConfiguration static class SerialTestConfiguration {
        @Bean @Primary SerialConnectionFactory simulatedSerial() { return SERIAL; }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("middleware.delivery.results-url", () -> "http://127.0.0.1:" + DOWNSTREAM.getAddress().getPort() + "/results");
        registry.add("middleware.delivery.queries-url", () -> "http://127.0.0.1:" + DOWNSTREAM.getAddress().getPort() + "/results");
    }
    @AfterAll static void stopDownstream() { DOWNSTREAM.stop(0); }

    @Test @org.junit.jupiter.api.Order(1)
    void forwardsSerialResultWithDurableHttpRetryAndStableIdempotencyKey() throws Exception {
        await().atMost(Duration.ofSeconds(5)).until(() -> SERIAL.active.get() != null);
        assertThat(SERIAL.opens.get()).isGreaterThanOrEqualTo(2); // First open failed deliberately.
        FAILURES.set(1);
        String raw = TestSettings.result("HTTP-RETRY");
        upload(raw);
        await().atMost(Duration.ofSeconds(8)).untilAsserted(() -> {
            var job = store.jobs(Channel.HTTP, 100).stream().filter(j -> store.inbox(UUID.fromString(j.messageId())).rawAstm().equals(raw)).findFirst().orElseThrow();
            assertThat(job.status()).isEqualTo(Status.DELIVERED);
            assertThat(job.attempts()).isEqualTo(2);
            assertThat(store.attempts(job.id())).hasSize(2);
        });
        var received = HTTP_RECEIVED.stream().filter(r -> r.body().contains("HTTP-RETRY")).toList();
        assertThat(received).hasSize(2);
        assertThat(received.get(0).idempotency()).isEqualTo(received.get(1).idempotency());
        JsonNode body = json.readTree(received.getLast().body());
        assertThat(body.path("message").path("patients").get(0).path("orders").get(0).path("results").get(0).path("value").asString()).isEqualTo("<=4");
        assertThat(body.path("rawAstm").asString()).isEqualTo(raw);
        String messageId = received.getLast().idempotency();
        var storedJob = store.jobFor(Channel.HTTP, messageId);
        assertThat(store.httpPayload(storedJob.id())).contains(received.getLast().body());
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            var entries = TestAuditLog.message(json, messageId);
            assertThat(entries).extracting(e -> e.path("stage").asString()).contains(
                    "ASTM_RECEIVED", "JSON_TRANSFORMED", "HTTP_SEND_ATTEMPT", "HTTP_RESPONSE", "DELIVERY_STATE_CHANGED");
            var outgoing = entries.stream().filter(e -> e.path("stage").asString().equals("HTTP_SEND_ATTEMPT")).toList();
            assertThat(outgoing).hasSize(2);
            assertThat(outgoing.get(0).path("details").path("httpBody").asString()).isEqualTo(received.get(0).body());
            assertThat(outgoing.get(1).path("details").path("httpBody").asString()).isEqualTo(received.get(1).body());
            assertThat(outgoing.get(0).path("details").path("attempt").asInt()).isEqualTo(1);
            assertThat(outgoing.get(1).path("details").path("attempt").asInt()).isEqualTo(2);
            var statuses = entries.stream().filter(e -> e.path("stage").asString().equals("HTTP_RESPONSE"))
                    .map(e -> e.path("details").path("httpStatus").asInt()).toList();
            assertThat(statuses).containsExactly(503, 200);
        });
        upload(raw); // Same complete ASTM message in a new session is not delivered twice.
        assertThat(store.jobs(Channel.HTTP, 100).stream().filter(j -> store.inbox(UUID.fromString(j.messageId())).rawAstm().equals(raw)).count()).isEqualTo(1);
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> assertThat(TestAuditLog.message(json, messageId))
                .anyMatch(e -> e.path("stage").asString().equals("ASTM_RECEIVED") && e.path("details").path("duplicate").asBoolean()));
    }

    @Test @org.junit.jupiter.api.Order(6)
    void retainsPreliminaryUploadsAndSendsOnlyTheCompleteFinalMessage() throws Exception {
        String finalRaw = TestSettings.result("FINALITY-ACC").replace("C|1",
                "R|2|^^^AST^^CIP|^>2^R^R^^NMIC/ID-485|||||F\rC|1");
        String preliminaryRaw = finalRaw.replace("|||||F", "|||||P");
        upload(preliminaryRaw);
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            var preliminary = store.jobs(Channel.HTTP, 100).stream()
                    .filter(j -> store.inbox(UUID.fromString(j.messageId())).rawAstm().equals(preliminaryRaw))
                    .findFirst().orElseThrow();
            assertThat(preliminary.status()).isEqualTo(Status.WITHHELD_PRELIMINARY);
        });
        var preliminary = store.jobs(Channel.HTTP, 100).stream()
                .filter(j -> store.inbox(UUID.fromString(j.messageId())).rawAstm().equals(preliminaryRaw))
                .findFirst().orElseThrow();
        // Simulate an already parsed preliminary HTTP job left queued by the older release.
        jdbc.update("UPDATE delivery_job SET status='QUEUED' WHERE id=?", preliminary.id().toString());
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(store.job(preliminary.id()).status()).isEqualTo(Status.WITHHELD_PRELIMINARY);
            assertThat(store.job(preliminary.id()).attempts()).isEqualTo(1);
        });
        assertThat(HTTP_RECEIVED).noneMatch(r -> r.body().contains("FINALITY-ACC"));

        String mixedRaw = finalRaw.replace("NMIC/ID-485|||||F", "NMIC/ID-485|||||P");
        upload(mixedRaw);
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            var mixed = store.jobs(Channel.HTTP, 100).stream()
                    .filter(j -> store.inbox(UUID.fromString(j.messageId())).rawAstm().equals(mixedRaw))
                    .findFirst().orElseThrow();
            assertThat(mixed.status()).isEqualTo(Status.WITHHELD_PRELIMINARY);
        });
        assertThat(HTTP_RECEIVED).noneMatch(r -> r.body().contains("FINALITY-ACC"));

        upload(finalRaw);
        await().atMost(Duration.ofSeconds(8)).untilAsserted(() -> {
            var completed = store.jobs(Channel.HTTP, 100).stream()
                    .filter(j -> store.inbox(UUID.fromString(j.messageId())).rawAstm().equals(finalRaw))
                    .findFirst().orElseThrow();
            assertThat(completed.status()).isEqualTo(Status.DELIVERED);
        });
        assertThat(HTTP_RECEIVED.stream().filter(r -> r.body().contains("FINALITY-ACC"))).hasSize(1);
    }

    @Test @org.junit.jupiter.api.Order(2)
    void httpOrderIsIdempotentAndSerialRetryRestartsWholeMessageAfterDisconnect() throws Exception {
        String body = "{\"orderId\":\"ORDER-1\",\"accession\":\"ACC-1\",\"isolate\":1,\"tests\":[{\"testCode\":\"NMICID4\",\"consumableSequence\":\"123456789012\",\"priority\":\"R\"}]}";
        var response = post("/api/v1/orders", body, true);
        assertThat(response.statusCode()).isEqualTo(202);
        assertThat(post("/api/v1/orders", body, true).statusCode()).isEqualTo(200);
        assertThat(post("/api/v1/orders", body.replace("ACC-1", "ACC-2"), true).statusCode()).isEqualTo(409);
        FakeConnection first = SERIAL.active.get();
        assertThat(first.take()).containsExactly((byte) ENQ);
        first.toApplication(ACK);
        byte[] firstFrame = first.take();
        assertThat(codec.decode(firstFrame, 240).number()).isEqualTo(1);
        first.close(); // Simulate a cable pull before the frame ACK arrives.
        await().atMost(Duration.ofSeconds(5)).until(() -> SERIAL.active.get() != first && SERIAL.active.get().isOpen());
        FakeConnection second = SERIAL.active.get();
        assertThat(second.take()).containsExactly((byte) ENQ);
        second.toApplication(ACK);
        byte[] restarted = second.take();
        assertThat(restarted).isEqualTo(firstFrame);
        while (true) {
            var frame = codec.decode(restarted, 240);
            second.toApplication(ACK);
            byte[] next = second.take();
            if (frame.last()) { assertThat(next).containsExactly((byte) EOT); break; }
            restarted = next;
        }
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            var job = store.jobFor(Channel.SERIAL, "ORDER-1");
            assertThat(job.status()).isEqualTo(Status.TRANSPORT_ACKNOWLEDGED);
            assertThat(job.attempts()).isEqualTo(2);
        });
        UUID jobId = store.jobFor(Channel.SERIAL, "ORDER-1").id();
        assertThat(post("/api/v1/jobs/" + jobId + "/reprocess", "{}", true).statusCode()).isEqualTo(409);
    }

    @Test @org.junit.jupiter.api.Order(3)
    void queryIsForwardedAndMatchingJsonReplyProducesFTerminator() throws Exception {
        String raw = "H|\\^&|||BD EpiCenter\rQ|1|^QUERY-ACC|||R\rL|1|N\r";
        upload(raw);
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(HTTP_RECEIVED).anyMatch(r -> r.body().contains("QUERY-ACC")));
        var job = store.jobs(Channel.HTTP, 100).stream().filter(j -> store.inbox(UUID.fromString(j.messageId())).rawAstm().equals(raw)).findFirst().orElseThrow();
        String body = "{\"orderId\":\"QUERY-REPLY\",\"accession\":\"QUERY-ACC\",\"replyToQueryId\":\"" + job.messageId() + "\",\"tests\":[{\"testCode\":\"NMICID4\"}]}";
        assertThat(post("/api/v1/orders", body.replace("QUERY-ACC", "WRONG"), true).statusCode()).isEqualTo(409);
        assertThat(post("/api/v1/orders", body, true).statusCode()).isEqualTo(202);
        FakeConnection serial = SERIAL.active.get();
        assertThat(serial.take()).containsExactly((byte) ENQ);
        serial.toApplication(ACK);
        StringBuilder sent = new StringBuilder();
        while (true) {
            var frame = codec.decode(serial.take(), 240);
            sent.append(frame.text()); serial.toApplication(ACK);
            if (frame.last()) break;
        }
        assertThat(serial.take()).containsExactly((byte) EOT);
        assertThat(sent.toString()).endsWith("L|1|F\r");
    }

    @Test @org.junit.jupiter.api.Order(4)
    void explicitNoDataReplyQueuesIWithoutInventingAnOrder() throws Exception {
        String raw = "H|\\^&|||BD EpiCenter\rQ|1|^MISSING-ACC|||R\rL|1|N\r";
        upload(raw);
        var job = store.jobs(Channel.HTTP, 100).stream().filter(j -> store.inbox(UUID.fromString(j.messageId())).rawAstm().equals(raw)).findFirst().orElseThrow();
        String path = "/api/v1/queries/" + job.messageId() + "/no-data";
        assertThat(post(path, "{\"replyId\":\"NO-DATA-1\"}", true).statusCode()).isEqualTo(202);
        assertThat(post(path, "{\"replyId\":\"NO-DATA-1\"}", true).statusCode()).isEqualTo(200);
        FakeConnection serial = SERIAL.active.get();
        assertThat(serial.take()).containsExactly((byte) ENQ);
        serial.toApplication(ACK);
        var frame = codec.decode(serial.take(), 240);
        assertThat(frame.text()).endsWith("L|1|I\r").doesNotContain("O|");
        serial.toApplication(ACK);
        assertThat(serial.take()).containsExactly((byte) EOT);
    }

    @Test @org.junit.jupiter.api.Order(5)
    void protectsApiAndValidatesOrderWithoutLeakingRejectedValues() throws Exception {
        assertThat(post("/api/v1/orders", "{}", false).statusCode()).isEqualTo(401);
        assertThat(post("/api/v1/orders", "{}", true).statusCode()).isEqualTo(400);
        assertThat(post("/api/v1/orders", "{\"orderId\":\"BAD\",\"accession\":\"A\",\"tests\":[null]}", true).statusCode()).isEqualTo(400);
        assertThat(post("/api/v1/orders", "{\"orderId\":\"BAD\",\"accession\":\"A\",\"tests\":[{\"testCode\":\"NMICID4\"}],\"unexpected\":true}", true).statusCode()).isEqualTo(400);
        assertThat(post("/api/v1/orders", " ".repeat(1_048_577), true).statusCode()).isEqualTo(413);
        var invalidId = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + environment.getProperty("local.server.port") + "/api/v1/jobs/not-a-uuid"))
                .header("X-API-Key", "test-key").GET().build();
        assertThat(client.send(invalidId, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(400);
    }

    @Test @org.junit.jupiter.api.Order(6)
    void malformedLogicalMessageIsLoggedAndReviewedWithoutAnHttpSend() throws Exception {
        String raw = "H|\\^&|||BD EpiCenter\rR|1|^^^AST_MIC|^<=4\rL|1|N\r";
        upload(raw);
        var job = store.jobs(Channel.HTTP, 100).stream().filter(j -> store.inbox(UUID.fromString(j.messageId())).rawAstm().equals(raw)).findFirst().orElseThrow();
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(store.job(job.id()).status()).isEqualTo(Status.REVIEW);
            var entries = TestAuditLog.message(json, job.messageId());
            assertThat(entries).extracting(e -> e.path("stage").asString()).contains("ASTM_RECEIVED", "JSON_TRANSFORM_FAILED");
            assertThat(entries).noneMatch(e -> e.path("stage").asString().equals("HTTP_SEND_ATTEMPT"));
            assertThat(entries.stream().filter(e -> e.path("stage").asString().equals("ASTM_RECEIVED")).findFirst().orElseThrow()
                    .path("details").path("rawAstm").asString()).isEqualTo(raw);
        });
    }

    @Test @org.junit.jupiter.api.Order(7)
    void portalOrderApiPersistsFullJsonWithoutSendingAnUnmappedTest() throws Exception {
        String id = "22222222-2222-4222-8222-222222222222";
        String body = """
                {"visitInfo":{"uuid":"%s","webSampleId":"PORTAL-API-ACC"},
                 "patientInfo":{"webPatientId":"PORTAL-PAT","webFirstName":"Test","webSampleId":"PORTAL-API-ACC"},
                 "panelArray":[{"test_id":"UNMAPPED-MICRO","webSampleId":"PORTAL-API-ACC","webPanelName":"Test culture"}]}
                """.formatted(id);
        var accepted = post("/api/v1/portal-orders", body, true);
        assertThat(accepted.statusCode()).isEqualTo(202);
        assertThat(accepted.body()).contains("PENDING_MAPPING", "UNMAPPED-MICRO");
        assertThat(post("/api/v1/portal-orders", body, true).statusCode()).isEqualTo(200);
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + environment.getProperty("local.server.port")
                + "/api/v1/portal-orders/" + id)).header("X-API-Key", "test-key").GET().build();
        assertThat(client.send(request, HttpResponse.BodyHandlers.ofString()).body())
                .contains("PORTAL-API-ACC", "PENDING_MAPPING", "\"orderProcessed\":false");
        String fakeBody = body.replace(id, "33333333-3333-4333-8333-333333333334")
                .replace("PORTAL-API-ACC", "PORTAL-TEST-ACC");
        var testOrder = post("/api/v1/portal-orders/test", fakeBody, true);
        assertThat(testOrder.statusCode()).isEqualTo(202);
        assertThat(testOrder.body()).contains("\"testOrder\":true", "\"transmissionEnabled\":false");
        var prematureEnable = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + environment.getProperty("local.server.port")
                + "/api/v1/portal-orders/33333333-3333-4333-8333-333333333334/test-transmission"))
                .header("X-API-Key", "test-key").header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"enabled\":true,\"confirmAccession\":\"PORTAL-TEST-ACC\"}"))
                .build();
        assertThat(client.send(prematureEnable, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(409);
        assertThat(store.jobs(Channel.SERIAL, 100)).noneMatch(j -> j.messageId().startsWith("PORTAL-"));
    }

    private void upload(String raw) throws Exception {
        await().atMost(Duration.ofSeconds(5)).until(() -> supervisor.status().get("protocol").equals("IDLE"));
        FakeConnection serial = SERIAL.active.get();
        serial.toApplication(ENQ); assertThat(serial.take()).containsExactly((byte) ACK);
        for (byte[] frame : codec.frames(raw, 240, true)) {
            serial.toApplication(frame); assertThat(serial.take()).containsExactly((byte) ACK);
        }
        serial.toApplication(EOT);
        await().atMost(Duration.ofSeconds(5)).until(() -> supervisor.status().get("protocol").equals("IDLE"));
    }
    private HttpResponse<String> post(String path, String body, boolean authenticated) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + environment.getProperty("local.server.port") + path))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        if (authenticated) request.header("X-API-Key", "test-key");
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
    private record Received(String idempotency, String body) {}
    private static HttpServer startDownstream() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/results", exchange -> {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                HTTP_RECEIVED.add(new Received(exchange.getRequestHeaders().getFirst("Idempotency-Key"), body));
                int status = FAILURES.getAndUpdate(v -> Math.max(0, v - 1)) > 0 ? 503 : 200;
                exchange.sendResponseHeaders(status, -1); exchange.close();
            });
            server.start(); return server;
        } catch (IOException e) { throw new ExceptionInInitializerError(e); }
    }
    private static class FakeFactory implements SerialConnectionFactory {
        AtomicInteger opens = new AtomicInteger();
        AtomicReference<FakeConnection> active = new AtomicReference<>();
        public SerialConnection open() throws IOException {
            if (opens.incrementAndGet() == 1) throw new IOException("Simulated initial connection failure");
            FakeConnection connection = new FakeConnection(); active.set(connection); return connection;
        }
        public List<PortInfo> ports() { return List.of(new PortInfo("SIMULATED", "In-memory EpiCenter peer")); }
    }
    private static class FakeConnection implements SerialConnection {
        BlockingQueue<Integer> incoming = new LinkedBlockingQueue<>();
        BlockingQueue<byte[]> outgoing = new LinkedBlockingQueue<>();
        volatile boolean open = true;
        public int read(Duration timeout) throws IOException {
            if (!open) throw new IOException("Simulated disconnected cable");
            try { Integer value = incoming.poll(timeout.toMillis(), TimeUnit.MILLISECONDS); return value == null ? -1 : value; }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
        }
        public void write(byte[] bytes) throws IOException { if (!open) throw new IOException("Closed"); outgoing.add(bytes.clone()); }
        public boolean isOpen() { return open; }
        public void close() { open = false; }
        void toApplication(int value) { incoming.add(value); }
        void toApplication(byte[] bytes) { for (byte b : bytes) incoming.add(b & 0xff); }
        byte[] take() throws InterruptedException {
            byte[] value = outgoing.poll(5, TimeUnit.SECONDS);
            assertThat(value).as("Expected serial output before timeout").isNotNull(); return value;
        }
    }
}
