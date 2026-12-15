package com.phinix.middleware.orders;

import com.phinix.middleware.queue.QueueModels.*;
import com.phinix.middleware.queue.QueueStore;
import com.phinix.middleware.results.EpicenterMessageParser;
import com.phinix.middleware.shared.ApiFailure;
import com.phinix.middleware.shared.Hashing;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
public class OrderService {
    public record Accepted(Order order, Job job, boolean duplicate) {}
    private final QueueStore store;
    private final EpicenterOrderEncoder encoder;
    private final EpicenterMessageParser parser;
    private final JsonMapper json;
    public OrderService(QueueStore store, EpicenterOrderEncoder encoder, EpicenterMessageParser parser, JsonMapper json) {
        this.store = store; this.encoder = encoder; this.parser = parser; this.json = json;
    }
    public Accepted accept(OrderRequest request) {
        String body = json.writeValueAsString(request);
        String fingerprint = Hashing.sha256(body);
        var existing = store.findOrder(request.orderId());
        if (existing.isPresent()) return existing(existing.get(), fingerprint);
        if (request.replyToQueryId() != null) {
            var query = store.inbox(request.replyToQueryId());
            var parsed = parser.parse(query.rawAstm());
            if (parsed.queries().stream().noneMatch(q -> request.accession().equals(q.accession())))
                throw new ApiFailure(HttpStatus.CONFLICT, "Order accession does not match the referenced query");
        }
        String astm = encoder.encode(request);
        try {
            var order = store.insertOrder(request.orderId(), fingerprint, body, astm, request.accession(), request.replyToQueryId());
            return new Accepted(order, store.jobFor(Channel.SERIAL, order.id()), false);
        } catch (DuplicateKeyException concurrentRequest) {
            return existing(store.order(request.orderId()), fingerprint);
        }
    }
    private Accepted existing(Order order, String fingerprint) {
        if (!order.fingerprint().equals(fingerprint))
            throw new ApiFailure(HttpStatus.CONFLICT, "orderId already exists with a different request; submit a new orderId for a change");
        return new Accepted(order, store.jobFor(Channel.SERIAL, order.id()), true);
    }
    public Accepted get(String id) { return new Accepted(store.order(id), store.jobFor(Channel.SERIAL, id), false); }
}
