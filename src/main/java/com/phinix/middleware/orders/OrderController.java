package com.phinix.middleware.orders;

import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;

@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {
    private final OrderService service;
    public OrderController(OrderService service) { this.service = service; }
    @PostMapping
    public ResponseEntity<OrderService.Accepted> submit(@Valid @RequestBody OrderRequest request) {
        var result = service.accept(request);
        return ResponseEntity.status(result.duplicate() ? 200 : 202)
                .location(URI.create("/api/v1/orders/" + request.orderId())).body(result);
    }
    @GetMapping("/{id}")
    public OrderService.Accepted get(@PathVariable String id) { return service.get(id); }
}
