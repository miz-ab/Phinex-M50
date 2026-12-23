package com.phinix.middleware.queue;

import com.phinix.middleware.MiddlewareApplication;
import com.phinix.middleware.TestSettings;
import com.phinix.middleware.astm.AstmFrameCodec;
import com.phinix.middleware.queue.QueueModels.*;
import com.phinix.middleware.results.ResultProcessingWorker;
import com.phinix.middleware.portal.PortalOrderService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.*;
import java.time.Instant;
import java.util.UUID;
import java.util.Map;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

/** Opt in with -Dmysql.tests=true; creates/removes only a unique schema owned by this test. */
@EnabledIfSystemProperty(named = "mysql.tests", matches = "true")
class MySqlPersistenceTest {
    private final String base = System.getenv().getOrDefault("MYSQL_TEST_SERVER", "jdbc:mysql://localhost:3307");
    private final String user = System.getenv().getOrDefault("MYSQL_TEST_USER", "root");
    private final String password = System.getenv().getOrDefault("MYSQL_TEST_PASSWORD", "root");
    private static final String OPTIONS = "?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&preserveInstants=true&sslMode=DISABLED&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=10000";

    @Test void realMysqlPreservesQueueFramesUtcTimeAndRestartRecovery() throws Exception {
        String schema = "epicenter_test_" + UUID.randomUUID().toString().replace("-", "");
        boolean created = false;
        try (Connection administration = DriverManager.getConnection(base + "/" + OPTIONS, user, password)) {
            try {
                try (Statement statement = administration.createStatement()) {
                    statement.execute("CREATE DATABASE " + schema + " CHARACTER SET utf8mb4 COLLATE utf8mb4_bin");
                    created = true;
                }
                UUID httpJob;
                String raw = TestSettings.result("MYSQL-TIME");
                Instant before = Instant.now().minusSeconds(1);
                try (var first = application(schema)) {
                    QueueStore store = first.getBean(QueueStore.class);
                    var session = store.begin();
                    var codec = new AstmFrameCodec();
                    var frames = codec.frames(raw, 240, true);
                    for (int i = 0; i < frames.size(); i++)
                        store.append(session, i + 1, codec.decode(frames.get(i), 240), i == frames.size() - 1 ? raw : null);
                    first.getBean(ResultProcessingWorker.class).processOne();
                    assertThat(first.getBean(JdbcTemplate.class).queryForObject("""
                            SELECT COUNT(*) FROM astm_result r
                            JOIN astm_order o ON o.id=r.order_row_id
                            JOIN astm_patient p ON p.id=o.patient_row_id
                            WHERE o.accession='MYSQL-TIME' AND p.patient_id='PAT123'
                            """, Integer.class)).isEqualTo(1);
                    Job claim = store.claim(Channel.HTTP).orElseThrow();
                    httpJob = claim.id();
                    assertThat(claim.createdAt()).isBetween(before, Instant.now().plusSeconds(1));
                    String largeJson = "{\"note\":\"" + "A".repeat(100_000) + "\"}";
                    store.insertOrder("MYSQL-ORDER", "fingerprint", largeJson, "H|\\^&\rL|1|N\r", "ACC-A", null);
                    assertThat(store.order("MYSQL-ORDER").requestJson()).isEqualTo(largeJson);
                    assertThat(store.claim(Channel.SERIAL)).isPresent();
                    var jdbc = first.getBean(JdbcTemplate.class);
                    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM receive_frame", Integer.class)).isEqualTo(frames.size());
                    assertThat(jdbc.queryForObject("SELECT @@session.time_zone", String.class)).isIn("+00:00", "UTC");
                    // A competing instance cannot run recovery while the first still owns its jobs.
                    assertThatThrownBy(() -> {
                        try (var competing = application(schema)) { fail("Second instance unexpectedly started"); }
                    }).hasStackTraceContaining("already owns this MySQL database");
                    assertThat(store.job(httpJob).status()).isEqualTo(Status.PROCESSING);
                }
                try (var restarted = application(schema)) {
                    QueueStore store = restarted.getBean(QueueStore.class);
                    assertThat(store.job(httpJob).status()).isEqualTo(Status.RETRY);
                    assertThat(store.inbox(UUID.fromString(store.job(httpJob).messageId())).rawAstm()).isEqualTo(raw);
                    assertThat(store.attempts(httpJob).getFirst().outcome()).isEqualTo("INTERRUPTED");
                    assertThat(store.jobFor(Channel.SERIAL, "MYSQL-ORDER").status()).isEqualTo(Status.RETRY);
                    Job next = store.claim(Channel.HTTP).orElseThrow();
                    store.succeed(next, "{}");
                    assertThat(store.job(httpJob).status()).isEqualTo(Status.DELIVERED);
                    var portal = restarted.getBean(PortalOrderService.class);
                    String portalId = UUID.randomUUID().toString();
                    String cmsTestId = "CMS-MICRO-TEST";
                    var payload = Map.<String,Object>of(
                            "visitInfo", Map.of("uuid", portalId, "webSampleId", "MYSQL-PORTAL"),
                            "patientInfo", Map.of("webPatientId", "PAT-PORTAL", "webFirstName", "Test", "webSampleId", "MYSQL-PORTAL"),
                            "panelArray", List.of(Map.of("test_id", cmsTestId, "webSampleId", "MYSQL-PORTAL")));
                    assertThat(portal.accept(payload).status()).isEqualTo("PENDING_MAPPING");
                    portal.configure(cmsTestId, new PortalOrderService.Mapping(cmsTestId, "TESTCODE", "FLUID", null));
                    assertThat(portal.receipt(portalId, false).status()).isEqualTo("READY");
                    String queryRaw = "H|\\^&|||BD EpiCenter\rQ|1|^MYSQL-PORTAL\rL|1|N\r";
                    var querySession = store.begin();
                    var queryCodec = new AstmFrameCodec();
                    store.append(querySession, 1, queryCodec.decode(queryCodec.encode(1, queryRaw, true), 240), queryRaw);
                    store.end(querySession, true, null);
                    assertThat(restarted.getBean(ResultProcessingWorker.class).processOne()).isTrue();
                    assertThat(portal.respondOne()).isTrue();
                    String queryId = restarted.getBean(JdbcTemplate.class).queryForObject(
                            "SELECT id FROM inbox_message WHERE raw_astm=?", String.class, queryRaw);
                    assertThat(store.order(store.inbox(UUID.fromString(queryId)).responseOrderId()).rawAstm())
                            .contains("MYSQL-PORTAL", "TESTCODE", "L|1|F\r");
                    String testOrderId = UUID.randomUUID().toString();
                    var testPayload = Map.<String,Object>of(
                            "visitInfo", Map.of("uuid", testOrderId, "webSampleId", "MYSQL-TEST"),
                            "patientInfo", Map.of("webPatientId", "TEST-PAT", "webFirstName", "TEST", "webSampleId", "MYSQL-TEST"),
                            "panelArray", List.of(Map.of("test_id", cmsTestId, "webSampleId", "MYSQL-TEST")));
                    assertThat(portal.acceptTest(testPayload).transmissionEnabled()).isFalse();
                    String testQuery = "H|\\^&|||BD EpiCenter\rQ|1|^MYSQL-TEST\rL|1|N\r";
                    var testSession = store.begin();
                    store.append(testSession, 1, queryCodec.decode(queryCodec.encode(1, testQuery, true), 240), testQuery);
                    store.end(testSession, true, null);
                    assertThat(restarted.getBean(ResultProcessingWorker.class).processOne()).isTrue();
                    assertThat(portal.respondOne()).isFalse();
                    assertThat(portal.setTestTransmission(testOrderId, "MYSQL-TEST", true).transmissionEnabled()).isTrue();
                    assertThat(portal.respondOne()).isTrue();
                }
            } finally {
                if (created && schema.matches("epicenter_test_[0-9a-f]{32}")) {
                    try (Statement statement = administration.createStatement()) { statement.execute("DROP DATABASE " + schema); }
                }
            }
        }
    }
    private ConfigurableApplicationContext application(String schema) {
        return new SpringApplicationBuilder(MiddlewareApplication.class).web(WebApplicationType.NONE).run(
                "--spring.datasource.url=" + base + "/" + schema + OPTIONS, "--spring.datasource.username=" + user,
                "--spring.datasource.password=" + password, "--middleware.serial.enabled=false",
                "--middleware.delivery.results-url=", "--middleware.delivery.queries-url=",
                "--middleware.audit.directory=target/mysql-test-logs", "--middleware.audit.enabled=false",
                "--spring.main.banner-mode=off", "--logging.level.root=OFF");
    }
}
