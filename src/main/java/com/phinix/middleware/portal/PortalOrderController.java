package com.phinix.middleware.portal;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.net.URI;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/portal-orders")
public class PortalOrderController {
    public record TestTransmission(boolean enabled, String confirmAccession) {}
    private final PortalOrderService service;
    public PortalOrderController(PortalOrderService service) { this.service = service; }
    @PostMapping
    public ResponseEntity<PortalOrderService.Receipt> accept(@RequestBody Map<String,Object> body) {
        var receipt = service.accept(body);
        return ResponseEntity.status(receipt.duplicate() ? 200 : 202)
                .location(URI.create("/api/v1/portal-orders/" + receipt.id())).body(receipt);
    }
    @PostMapping("/test")
    public ResponseEntity<PortalOrderService.Receipt> acceptTest(@RequestBody Map<String,Object> body) {
        var receipt = service.acceptTest(body);
        return ResponseEntity.status(receipt.duplicate() ? 200 : 202)
                .location(URI.create("/api/v1/portal-orders/" + receipt.id())).body(receipt);
    }
    @GetMapping("/{id}")
    public PortalOrderService.Receipt get(@PathVariable String id) { return service.receipt(id, false); }
    @PutMapping("/{id}/test-transmission")
    public PortalOrderService.Receipt testTransmission(@PathVariable String id,
                                                       @RequestBody TestTransmission body) {
        return service.setTestTransmission(id, body.confirmAccession(), body.enabled());
    }
}
