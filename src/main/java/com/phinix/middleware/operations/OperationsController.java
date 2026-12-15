package com.phinix.middleware.operations;

import com.phinix.middleware.astm.EpicenterFieldMap;
import com.phinix.middleware.queue.QueueStore;
import com.phinix.middleware.queue.DatabaseInstanceGuard;
import com.phinix.middleware.serial.SerialSupervisor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class OperationsController {
    private final SerialSupervisor serial;
    private final QueueStore store;
    private final EpicenterFieldMap map;
    private final DatabaseInstanceGuard instanceGuard;
    public OperationsController(SerialSupervisor serial, QueueStore store, EpicenterFieldMap map, DatabaseInstanceGuard instanceGuard) { this.serial = serial; this.store = store; this.map = map; this.instanceGuard = instanceGuard; }
    @GetMapping("/health") public Map<String, Object> health() { return Map.of("application", instanceGuard.healthy() ? "UP" : "DEGRADED", "serial", serial.status(), "queues", store.counts()); }
    @GetMapping("/serial/ports") public Object ports() { return serial.ports(); }
    @GetMapping("/field-map") public Map<String, String> fieldMap() { return map.specification(); }
}
