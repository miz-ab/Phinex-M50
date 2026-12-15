package com.phinix.middleware.queue;

import com.phinix.middleware.queue.QueueModels.*;
import com.phinix.middleware.audit.TestAuditLog;
import com.phinix.middleware.TestSettings;
import com.phinix.middleware.astm.AstmFrameCodec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import java.time.OffsetDateTime;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.datasource.url=jdbc:h2:mem:ordering-tests;DB_CLOSE_DELAY=-1",
        "middleware.serial.enabled=false", "middleware.delivery.results-url=", "middleware.delivery.queries-url="
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
class QueueOrderingTest {
    @Autowired QueueStore store;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired JsonMapper json;

    @Test void rolledBackReceiveIsNotReportedAsCommittedInTheMessageLog() {
        var session = store.begin();
        var codec = new AstmFrameCodec();
        var frame = codec.decode(codec.encode(1, "H|\\^&\rL|1|N\r", true), 240);
        var rolledBackId = new AtomicReference<String>();
        new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
            store.append(session, 1, frame, TestSettings.result("ROLLBACK-AUDIT"));
            rolledBackId.set(store.jobs(Channel.HTTP, 100).getFirst().messageId());
            transaction.setRollbackOnly();
        });
        assertThat(TestAuditLog.message(json, rolledBackId.get())).isEmpty();
        assertThatThrownBy(() -> store.inbox(java.util.UUID.fromString(rolledBackId.get()))).hasMessageContaining("not found");
    }

    @Test void delayedOrReviewOrderBlocksOnlyLaterOrdersForItsAccession() {
        store.insertOrder("A-FIRST", "a", "{}", "H|\\^&\rL|1|N\r", "ACC-A", null);
        store.insertOrder("A-LATER", "b", "{}", "H|\\^&\rL|1|N\r", "ACC-A", null);
        store.insertOrder("B-FIRST", "c", "{}", "H|\\^&\rL|1|N\r", "ACC-B", null);
        Job first = store.claim(Channel.SERIAL).orElseThrow();
        assertThat(first.messageId()).isEqualTo("A-FIRST");
        store.fail(first, false, "Simulated disconnected session", null);
        jdbc.update("UPDATE delivery_job SET next_attempt_at=? WHERE id=?", OffsetDateTime.now().plusHours(1), first.id().toString());
        Job unrelated = store.claim(Channel.SERIAL).orElseThrow();
        assertThat(unrelated.messageId()).isEqualTo("B-FIRST");
        store.succeed(unrelated, null);
        assertThat(store.claim(Channel.SERIAL)).isEmpty();
        store.requeue(first.id(), false);
        Job retried = store.claim(Channel.SERIAL).orElseThrow();
        assertThat(retried.messageId()).isEqualTo("A-FIRST");
        store.fail(retried, true, "Needs operator review", null);
        assertThat(store.claim(Channel.SERIAL)).isEmpty();
        store.requeue(first.id(), false);
        store.succeed(store.claim(Channel.SERIAL).orElseThrow(), null);
        Job later = store.claim(Channel.SERIAL).orElseThrow();
        assertThat(later.messageId()).isEqualTo("A-LATER");
        store.succeed(later, null);
    }
}
