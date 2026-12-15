package com.phinix.middleware.queue;

import com.phinix.middleware.MiddlewareApplication;
import com.phinix.middleware.TestSettings;
import com.phinix.middleware.astm.AstmFrameCodec;
import com.phinix.middleware.queue.QueueModels.*;
import com.phinix.middleware.results.ResultProcessingWorker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.nio.file.Path;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class RestartPersistenceTest {
    @TempDir Path temporary;
    @Test void fileDatabaseRetainsMessagesRecoversOwnershipAndKeepsInterruptedFrames() {
        String database = "jdbc:h2:file:" + temporary.resolve("epicenter").toAbsolutePath().toString().replace('\\','/') + ";DB_CLOSE_ON_EXIT=FALSE;WRITE_DELAY=0";
        String raw = TestSettings.result("RESTART");
        UUID httpJob;
        Job interruptedOwnership;
        try (var first = application(database)) {
            QueueStore store = first.getBean(QueueStore.class);
            var session = store.begin();
            var codec = new AstmFrameCodec();
            // Persist one complete logical message and leave another session interrupted.
            var frame = codec.decode(codec.encode(1, "H|\\^&\rL|1|N\r", true), 240);
            store.append(session, 1, frame, raw);
            first.getBean(ResultProcessingWorker.class).processOne();
            var saved = store.inbox(UUID.fromString(store.jobs(Channel.HTTP, 1).getFirst().messageId()));
            assertThat(saved.processingState()).isEqualTo(ProcessingState.READY);
            assertThat(saved.parsedJson()).contains("RESTART");
            assertThat(store.jobs(Channel.HTTP, 1).getFirst().attempts()).isZero();
            interruptedOwnership = store.claim(Channel.HTTP).orElseThrow();
            httpJob = interruptedOwnership.id();
            store.insertOrder("RESTART-ORDER", "fingerprint", "{}", "H|\\^&\rP|1\rL|1|N\r", "A", null);
            assertThat(store.claim(Channel.SERIAL)).isPresent();
        }
        try (var second = application(database)) {
            QueueStore store = second.getBean(QueueStore.class);
            assertThat(store.job(httpJob).status()).isEqualTo(Status.RETRY);
            assertThat(store.inbox(UUID.fromString(store.job(httpJob).messageId())).rawAstm()).isEqualTo(raw);
            assertThat(store.attempts(httpJob).getFirst().outcome()).isEqualTo("INTERRUPTED");
            assertThat(store.jobFor(Channel.SERIAL, "RESTART-ORDER").status()).isEqualTo(Status.RETRY);
            Job retry = store.claim(Channel.HTTP).orElseThrow();
            assertThat(retry.attempts()).isEqualTo(2);
            store.succeed(retry, "{}");
            assertThatThrownBy(() -> store.requeue(httpJob, false)).hasMessageContaining("allowDuplicate");
            store.requeue(httpJob, true);
            assertThat(store.job(httpJob).status()).isEqualTo(Status.QUEUED);
            assertThat(store.attempts(httpJob)).hasSize(2);
            second.getBean(ResultProcessingWorker.class).processOne();
            Job newCycle = store.claim(Channel.HTTP).orElseThrow();
            assertThat(newCycle.attempts()).isEqualTo(interruptedOwnership.attempts());
            assertThatThrownBy(() -> store.succeed(interruptedOwnership, "{}"))
                    .hasMessageContaining("ownership changed");
            store.succeed(newCycle, "{}");
            var jdbc = second.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
            assertThat(jdbc.queryForObject("SELECT state FROM receive_session", String.class)).isEqualTo("INTERRUPTED");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM receive_frame", Integer.class)).isEqualTo(1);
        }
    }
    private ConfigurableApplicationContext application(String database) {
        return new SpringApplicationBuilder(MiddlewareApplication.class).profiles("test").web(WebApplicationType.NONE).run(
                "--spring.datasource.url=" + database, "--middleware.serial.enabled=false", "--middleware.delivery.results-url=",
                "--middleware.delivery.queries-url=", "--spring.main.banner-mode=off", "--logging.level.root=WARN");
    }
}
