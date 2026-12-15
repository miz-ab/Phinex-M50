package com.phinix.middleware.queries;

import com.phinix.middleware.orders.EpicenterOrderEncoder;
import com.phinix.middleware.orders.OrderService;
import com.phinix.middleware.queue.QueueModels.*;
import com.phinix.middleware.queue.QueueStore;
import com.phinix.middleware.results.EpicenterMessageParser;
import com.phinix.middleware.shared.ApiFailure;
import com.phinix.middleware.shared.Hashing;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

/** Explicit negative replies: a CMS outage must never silently become "no order exists". */
@RestController
@RequestMapping("/api/v1/queries")
public class QueryController {
    public record NoData(@NotBlank @Size(max = 100) @Pattern(regexp = "[A-Za-z0-9._:-]+") String replyId) {}
    private final QueueStore store;
    private final EpicenterMessageParser parser;
    private final EpicenterOrderEncoder encoder;
    private final JsonMapper json;
    public QueryController(QueueStore store, EpicenterMessageParser parser, EpicenterOrderEncoder encoder, JsonMapper json) {
        this.store = store; this.parser = parser; this.encoder = encoder; this.json = json;
    }
    @PostMapping("/{id}/no-data")
    public ResponseEntity<OrderService.Accepted> noData(@PathVariable UUID id, @Valid @RequestBody NoData request) {
        String fingerprint = Hashing.sha256("NO_DATA\n" + id + "\n" + request.replyId());
        var previous = store.findOrder(request.replyId());
        if (previous.isPresent()) return duplicate(previous.get(), fingerprint);
        var query = parser.parse(store.inbox(id).rawAstm());
        if (query.queries().size() != 1 || query.queries().getFirst().accession().isBlank())
            throw new ApiFailure(HttpStatus.CONFLICT, "Expected a single EpiCenter accession query");
        try {
            var order = store.insertOrder(request.replyId(), fingerprint, json.writeValueAsString(request), encoder.noDataReply(), query.queries().getFirst().accession(), id);
            return ResponseEntity.accepted().body(new OrderService.Accepted(order, store.jobFor(Channel.SERIAL, order.id()), false));
        } catch (DuplicateKeyException concurrent) { return duplicate(store.order(request.replyId()), fingerprint); }
    }
    private ResponseEntity<OrderService.Accepted> duplicate(Order order, String fingerprint) {
        if (!order.fingerprint().equals(fingerprint)) throw new ApiFailure(HttpStatus.CONFLICT, "replyId/orderId already belongs to a different request");
        return ResponseEntity.ok(new OrderService.Accepted(order, store.jobFor(Channel.SERIAL, order.id()), true));
    }
}
