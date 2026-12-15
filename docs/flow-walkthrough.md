# Order and result flow

The CMS and EpiCenter communicate through this middleware. The CMS uses HTTP JSON. EpiCenter uses a COM port and ASTM E1381 frames containing E1394 records. MySQL holds the work between these interfaces; there is no RabbitMQ service.

## CMS order to EpiCenter

1. `POST /api/v1/orders` validates the JSON request and its `orderId`. A repeated identical request returns the existing order; a changed request with the same ID returns 409.
2. `OrderService.accept` constructs and validates the ASTM text before accepting the order. `QueueStore.insertOrder` commits the original JSON, the ASTM snapshot, and a `SERIAL` job together. The API returns 202 only after that commit. This keeps every retry byte-for-byte consistent.
3. `SerialSupervisor` claims one due serial job, opens the configured COM port, and offers the stored message to `AstmSession`. An earlier unfinished order for the same accession blocks later ones for that accession.
4. `AstmSession` sends ENQ, waits for ACK, sends numbered ASTM frames, waits for an ACK after each frame, and sends EOT. Only then does `SerialSupervisor` mark the job `TRANSPORT_ACKNOWLEDGED`. NAK, timeout, or disconnect leads to retry or operator review. This state proves frame transport acknowledgment, not that EpiCenter accepted the order logically. Check the EpiCenter LIS error log for application-level rejection.

Inspect the accepted order with `GET /api/v1/orders/{orderId}`. Its response includes the serial job ID. Inspect job state and attempts with `GET /api/v1/jobs/{jobId}` and `GET /api/v1/jobs/{jobId}/attempts`. The saved ASTM text is at `GET /api/v1/jobs/{jobId}/payload`.

## EpiCenter result to CMS

1. `SerialSupervisor` reads bytes from EpiCenter. `AstmSession` verifies frame number and checksum. `QueueStore.append` commits each accepted frame before the middleware transmits its frame ACK. The completing frame also commits one raw `inbox_message` and an `HTTP` job. A duplicate whole message maps to the same inbox ID.
2. `ResultProcessingWorker` parses the saved raw ASTM independently of network configuration. It saves the structured JSON in `inbox_message.parsed_json` and sets `processing_state=READY`. A logical parsing failure keeps the raw ASTM, sets `processing_state=REVIEW`, and puts its HTTP job in `REVIEW`.
3. With an HTTP destination configured, `HttpDeliveryWorker` claims a `READY` HTTP job, builds the CMS envelope, saves the exact outgoing body in `delivery_job.payload_json`, then POSTs it. The `eventId` and `Idempotency-Key` are the stable inbox UUID. A 2xx response marks `DELIVERED`. Network errors, 408, 429, and 5xx retry; other responses require review. The CMS should deduplicate by event ID and return 2xx only after it has saved the event.

Inspect the raw and parsed result with `GET /api/v1/results/{eventId}`. Find HTTP jobs using `GET /api/v1/jobs?channel=HTTP&limit=50`. Inspect the exact outgoing JSON using `GET /api/v1/jobs/{jobId}/payload`. Manual `POST /api/v1/jobs/{jobId}/reprocess` parses the retained raw ASTM again using current field mappings.

`GET /api/v1/health` reports queue counts and serial connection state, including cumulative received/sent byte counts and last activity timestamps. `CONNECTED` only means the COM port is open; observed incoming bytes and successful ASTM sessions provide stronger evidence of communication. Full payload stages appear in `logs/messages.jsonl`; operational serial and worker events appear in `logs/application.log`.
