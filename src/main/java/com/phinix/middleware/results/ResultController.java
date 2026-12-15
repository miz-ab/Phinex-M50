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
    public ResultController(QueueStore store) { this.store = store; }
    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable UUID id) {
        return Map.of("message", store.inbox(id), "delivery", store.jobFor(Channel.HTTP, id.toString()));
    }
}
