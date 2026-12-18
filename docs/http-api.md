# HTTP API contracts

All identifiers and data in the examples are synthetic. The API accepts JSON and returns JSON/problem-details. Requests are limited to 1 MiB, including chunked requests. Unknown JSON properties are rejected to catch misspelled order fields.

Send `X-API-Key: <MIDDLEWARE_API_KEY>` if configured. Binding beyond loopback requires that key. Use HTTPS at a reverse proxy when calls cross a network; keep the application's internal listener restricted to the intended interface.

## Submit an order

```powershell
$order = Get-Content .\examples\order.json -Raw
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8092/api/v1/orders `
  -ContentType application/json -Body $order
```

An initial submission returns **202 Accepted** with `Location: /api/v1/orders/{orderId}` and a body containing:

```json
{
  "order": {
    "id": "CMS-ORDER-DEMO-001",
    "fingerprint": "<sha256>",
    "requestJson": "<stored original request>",
    "rawAstm": "H|...\rP|...\rO|...\rL|1|N\r",
    "accession": "DEMO-0001",
    "queryId": null,
    "createdAt": "2026-12-11T09:00:00Z"
  },
  "job": {
    "id": "<job UUID>",
    "channel": "SERIAL",
    "messageId": "CMS-ORDER-DEMO-001",
    "status": "QUEUED",
    "attempts": 0,
    "nextAttemptAt": "2026-12-11T09:00:00Z",
    "lastError": null,
    "createdAt": "2026-12-11T09:00:00Z",
    "updatedAt": "2026-12-11T09:00:00Z"
  },
  "duplicate": false
}
```

The worker may already have claimed the job when its response is read, so the returned state can be `PROCESSING`. Acceptance is recorded durably before 202; it does not mean the order has reached or been accepted by EpiCenter.

Repeating the same structured request with the same `orderId` returns **200** and the existing job. Reusing the ID with changed content returns **409**. JSON formatting/property order does not affect this comparison. A changed order requires a new `orderId` and must follow the lab's amendment workflow.

An order contains one accession, optional patient/isolate information and one or more tests. EpiCenter can accept a blank consumable sequence as an LIS test order (BD manual p. 23); whether it associates with a Phoenix M50 panel must be validated in your EpiCenter workflow. This is different from a direct-M50 order connection.

Values must be printable ASCII without `|`, `\`, `^`, `&` or control characters. Dates use ISO JSON formats (`yyyy-MM-dd`, `yyyy-MM-dd'T'HH:mm:ss`), then convert to BD local date/time strings. Empty `priority` is represented by omission/null; supported explicit priorities are `A` and `R`. Patient ID is required when a patient object is provided. Supported lengths follow the EpiCenter manual: patient ID 16, accession 20, test code 20, consumable sequence 17, combined name 40 characters.

## Receive results at Mirth / CMS

Configure a Mirth HTTP Listener with JSON inbound data, Plain Body, and a URL such as `http://127.0.0.1:8090/instrument/results/`. Set the application's `RESULTS_URL` to that exact URL. That listener is independent of Mirth administration ports 8080/8443. If sending directly to CMS, set its endpoint instead.

The middleware **posts** to `RESULTS_URL`; it does not expose a POST endpoint for the CMS to pull instrument results. The mapped `message.patients[].orders[].results[]` hierarchy is read from `astm_patient`, `astm_order`, and `astm_result` (with comments and queries from their own tables). Header fields and the original record list come from the retained parsed JSON; `rawAstm` comes from the retained raw inbox message. The exact outgoing body is saved in `delivery_job.payload_json` before each first HTTP attempt and reused for retries.

The application posts a **ResultEnvelope**:

```json
{
  "schemaVersion": 1,
  "eventId": "<stable inbox UUID>",
  "instrumentId": "EPICENTER-01",
  "kind": "RESULT",
  "receivedAt": "2026-12-11T09:00:00Z",
  "sourceTimezone": "Africa/Nairobi",
  "message": {
    "sender": "Becton Dickinson",
    "version": "V1.00",
    "messageTimestamp": "20261211120000",
    "terminationCode": "N",
    "patients": [
      {
        "patientId": "DEMO-PAT-001",
        "name": "Example Patient",
        "birthDate": "19900101",
        "sex": "M",
        "orders": [
          {
            "accession": "DEMO-0001",
            "isolate": "1",
            "organism": "",
            "testCode": "NMICID4",
            "consumableSequence": "123456789012",
            "isolateLevel": false,
            "results": [
              {
                "type": "AST_MIC",
                "consumableSequence": "123456789012",
                "antimicrobialCode": "AM",
                "statusCode": "INST_COMPLETE",
                "value": "<=4",
                "finalInterpretation": "S",
                "preliminaryFinal": "F"
              }
            ],
            "comments": []
          }
        ],
        "comments": []
      }
    ],
    "queries": [],
    "records": []
  },
  "rawAstm": "<complete original ASTM record text>"
}
```

This is an abbreviated payload. The actual schema also includes concentration/unit, interpreted/expert interpretations for AST results, source instrument, original timestamps, raw result components and resistance markers. Every parsed record is retained in `message.records` with its complete field list and original record text; unknown records remain there. `rawAstm` is the entire original message. MIC/composite values are **strings**, not floating-point numbers. The parser does not infer missing units or reinterpret clinical codes.

Kinds are `RESULT`, `QUERY`, `MIXED` and `CONTROL`. `CONTROL` includes empty H/L query responses; it must not be treated as a clinical result. Patient and order arrays preserve the hierarchy of repeated records. `P`/`F` status is retained independently of test status. The receiving application determines specimen linkage, release rules and corrections.

Headers:

```text
Content-Type: application/json
Accept: application/json
Idempotency-Key: <same value as eventId>
Authorization: Bearer <DOWNSTREAM_BEARER_TOKEN, if configured>
```

Return 2xx only after durable acceptance. For duplicates, return a successful response referencing the already accepted event. Do not return HTTP 200 with an application-error object: this gateway treats every 2xx as delivered. Redirects are not followed. 408, 429, 5xx and network failures retry with exponential backoff; other non-2xx responses enter `REVIEW`. No response body or authorization token is logged.

## EpiCenter queries

Because `Enable LIS Query` is checked in the photos, Q records are accepted durably and forwarded as JSON. A separate `QUERIES_URL` is optional; otherwise they use `RESULTS_URL`. The CMS must inspect `kind` and respond through the middleware's order API. The HTTP response to the event POST is only an acceptance acknowledgment, not an ASTM reply.

To return an order, submit the normal order JSON with:

```json
{
  "orderId": "CMS-QUERY-REPLY-001",
  "accession": "DEMO-0001",
  "replyToQueryId": "<query eventId>",
  "tests": [{"testCode": "NMICID4", "priority": "R"}]
}
```

The accession must match the query. The generated message ends in `L|1|F`. The inbox records the queued response ID; a second, different response to that same query is rejected. Retrying the same `orderId` and body returns the existing response.

If the CMS has confirmed that no information is available, it can explicitly request an H/L reply with termination code `I`:

```http
POST /api/v1/queries/<query-eventId>/no-data
Content-Type: application/json

{"replyId":"CMS-NO-DATA-001"}
```

An outage never automatically becomes a no-data reply. The queue can preserve a query during an outage, but that does not extend EpiCenter's own query timeout. Confirm its timeout and recovery behavior during commissioning. No automatic query-expiry or stale-order cancellation is implemented.

## Inspect and reprocess

```powershell
Invoke-RestMethod 'http://127.0.0.1:8092/api/v1/jobs?channel=HTTP&limit=50'
Invoke-RestMethod 'http://127.0.0.1:8092/api/v1/jobs?channel=SERIAL&limit=50'
Invoke-RestMethod 'http://127.0.0.1:8092/api/v1/jobs/<job-id>/attempts'
Invoke-RestMethod -Method Post 'http://127.0.0.1:8092/api/v1/jobs/<job-id>/reprocess' `
  -ContentType application/json -Body '{}'
```

Reprocessing a `PROCESSING` job returns 409. Replaying a `DELIVERED` or `TRANSPORT_ACKNOWLEDGED` job requires `{"allowDuplicate":true}`. A manual retry preserves all prior attempt rows, resets the current retry budget and immediately makes the job eligible. Attempt numbers restart within the new manual cycle; attempt UUIDs and timestamps distinguish historical cycles.

`GET /api/v1/jobs/{jobId}/payload` returns the latest prepared HTTP body or the stored outbound ASTM as a `body` string, with `contentType` and `jobId`. HTTP payloads are saved before the network request; the endpoint returns 204 if no body has been prepared. Per-attempt payload and response logs are in `logs/messages.jsonl`; see [message logging](message-logging.md).

HTTP reprocessing regenerates JSON from retained raw ASTM and current field mappings, preserving the original `eventId`. If the receiving system already accepted that ID, it will normally deduplicate a replay; agree a correction/version process before intentionally remapping delivered data. Serial replay uses the original ASTM bytes/text and may retransmit an order already seen by EpiCenter.
