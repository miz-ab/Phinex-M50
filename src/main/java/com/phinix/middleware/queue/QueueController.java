package com.phinix.middleware.queue;

import com.phinix.middleware.queue.QueueModels.*;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.UUID;

@Validated
@RestController
@RequestMapping("/api/v1/jobs")
public class QueueController {
    public record Replay(Boolean allowDuplicate) {}
    public record Payload(UUID jobId, String contentType, String body) {}
    private final QueueStore store;
    public QueueController(QueueStore store) { this.store = store; }
    @GetMapping
    public List<Job> list(@RequestParam(defaultValue = "HTTP") Channel channel,
                          @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) { return store.jobs(channel, limit); }
    @GetMapping("/{id}") public Job get(@PathVariable UUID id) { return store.job(id); }
    @GetMapping("/{id}/attempts") public List<Attempt> attempts(@PathVariable UUID id) { return store.attempts(id); }
    @GetMapping("/{id}/payload")
    public ResponseEntity<Payload> payload(@PathVariable UUID id) {
        var job = store.job(id);
        if (job.channel() == Channel.SERIAL)
            return ResponseEntity.ok(new Payload(id, "text/plain", store.order(job.messageId()).rawAstm()));
        return store.httpPayload(id).map(body -> ResponseEntity.ok(new Payload(id, "application/json", body)))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }
    @PostMapping("/{id}/reprocess")
    public Job replay(@PathVariable UUID id, @RequestBody(required = false) Replay replay) {
        return store.requeue(id, replay != null && Boolean.TRUE.equals(replay.allowDuplicate()));
    }
}
