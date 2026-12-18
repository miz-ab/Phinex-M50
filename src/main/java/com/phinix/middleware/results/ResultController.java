package com.phinix.middleware.results;

import com.phinix.middleware.queue.QueueStore;
import com.phinix.middleware.queue.QueueModels.*;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/results")
public class ResultController {
    private final QueueStore store;
    private final AstmRelationalStore relational;
    public ResultController(QueueStore store, AstmRelationalStore relational) { this.store = store; this.relational = relational; }
    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable UUID id) {
        return Map.of("message", store.inbox(id), "delivery", store.jobFor(Channel.HTTP, id.toString()));
    }
    @GetMapping("/{id}/relations")
    public Map<String, Object> relations(@PathVariable UUID id) {
        store.inbox(id);
        return relational.view(id);
    }
}
