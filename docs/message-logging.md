# Message logging

Payload logging is enabled by default. It uses a dedicated JSON-lines file, with each received, transformed and outgoing message correlated by `messageId`. For EpiCenter uploads this is the same UUID sent to the CMS as `eventId` and `Idempotency-Key`. For orders it is the accepted `orderId`/`replyId`.

## Files

| File | Content |
| --- | --- |
| `logs/messages.jsonl` | Complete raw ASTM, transformed JSON, exact outgoing HTTP bodies, order conversions, attempt metadata and delivery states |
| `logs/application.log` | Application startup, serial open/reconnect events and operational errors |
| `logs/archive/` | Compressed date/size-rotated archives |

Paths are relative to the working directory used to start the application. The full-payload logger is non-additive: its entries are routed only to `messages.jsonl`, not to the console or `application.log`. Authorization headers, API keys and downstream bearer tokens are not included. Destination metadata omits URL user-info, query strings and fragments. The configured payload itself is logged in full.

## Result stages

| Stage | Logged content |
| --- | --- |
| `ASTM_RECEIVED` | Original assembled ASTM text, instrument ID, receive-session ID and duplicate flag, after database commit |
| `JSON_TRANSFORMED` | Parsed patient/order/result hierarchy and original record fields after durable local processing |
| `JSON_TRANSFORM_FAILED` | Logical mapping/parsing failure; original raw message remains available |
| `HTTP_SEND_ATTEMPT` | Exact JSON string supplied to the HTTP client, destination path, POST method, job/attempt IDs and idempotency key |
| `HTTP_RESPONSE` | Returned HTTP status, including failure statuses such as 503 |
| `HTTP_SEND_FAILED` | Network, timeout, interruption or request-configuration failure |
| `DELIVERY_STATE_CHANGED` | Committed delivered/retry/review state, error summary and next-attempt time |
| `JOB_REQUEUED` | Explicit manual reprocessing/replay request after commit |

The transformed object and HTTP body are different views: the transformed object is the parsed `message`; the outgoing body is the full envelope containing that object plus event ID, source timezone, received time and raw ASTM.

`JSON_TRANSFORMED` appears after local parsing is saved in MySQL, even when both destination URLs are blank. The HTTP job remains queued until a destination is configured. Each HTTP retry gets its own send/response entries and reuses the saved outgoing body. Manual reprocessing clears the parsed result and produces a new transformation. `attemptId` distinguishes ownership cycles even if a manual requeue resets the attempt number.

`HTTP_SEND_ATTEMPT` means a network attempt was about to start, not proof that the remote server received it. Only the response and committed delivery state show its known outcome. An exact retransmission of a completed ASTM message is logged with `duplicate=true` and the original message ID; it does not create a second HTTP job.

The raw message in this file is the complete logical H/P/O/R/C/Q/L text. It is not a byte-by-byte ENQ/ACK/NAK capture. Accepted physical frames, including their control/checksum bytes, remain in MySQL's `receive_frame` journal. Incomplete sessions and rejected frames do not become complete result log entries.

## Order stages

`ORDER_JSON_RECEIVED` records the accepted canonical JSON request. `ORDER_ASTM_GENERATED` records its complete generated ASTM message. Both are emitted only after the acceptance transaction commits. `ASTM_SEND_ATTEMPT` records the ASTM text and serial port for each whole-message send attempt; final transport acknowledgment/retry/review is recorded as `DELIVERY_STATE_CHANGED`. Individual frame retransmissions are handled by the protocol engine rather than producing another whole-message attempt entry.

## View and correlate

```powershell
Get-Content .\logs\messages.jsonl -Tail 20 -Wait
```

Each physical line is one JSON object. ASTM carriage returns and other control characters are escaped inside JSON strings, preserving the message without creating misleading extra log lines.

To inspect one event:

```powershell
$eventId = '<eventId from the HTTP job>'
$entries = Get-Content .\logs\messages.jsonl |
    ForEach-Object { $_ | ConvertFrom-Json } |
    Where-Object { $_.messageId -eq $eventId }
$entries | Select-Object timestamp, stage

# Original complete ASTM:
($entries | Where-Object stage -eq 'ASTM_RECEIVED' | Select-Object -First 1).details.rawAstm

# Structured result:
($entries | Where-Object stage -eq 'JSON_TRANSFORMED' | Select-Object -Last 1).details.transformed |
    ConvertTo-Json -Depth 30

# Exact JSON body used by the most recent HTTP attempt:
($entries | Where-Object stage -eq 'HTTP_SEND_ATTEMPT' | Select-Object -Last 1).details.httpBody
```

## Inspect the persisted outgoing body

The HTTP body is saved in `delivery_job.payload_json` **before** starting the HTTP request. It is also available through:

```http
GET /api/v1/jobs/<jobId>/payload
```

The response contains `jobId`, `contentType` and `body`. For HTTP, `body` is the exact most recently prepared envelope JSON string; before preparation the endpoint returns 204. For serial jobs it returns the stored ASTM text. Add `X-API-Key` when configured.

## Configuration and retention

```properties
middleware.audit.enabled=${MESSAGE_AUDIT_ENABLED:true}
middleware.audit.directory=${MESSAGE_AUDIT_DIRECTORY:./logs}
middleware.audit.max-file-size=10MB
middleware.audit.max-history=14
middleware.audit.total-size-cap=1GB
```

The message file rolls daily or by size, with 14 daily archive periods and a 1 GB archive cap. The operational log has a separate 256 MB archive cap. These are diagnostic logs, not the retry queue or an immutable compliance archive. MySQL remains the durable source for recovery: file rotation, process interruption, disk/logging errors or disabling payload logging can leave gaps in file history. Disabling payload logging does not disable message persistence or delivery.

The `logs` directory is excluded from version control. Files contain the complete message data, so keep access limited to the people who inspect the laboratory interface.
