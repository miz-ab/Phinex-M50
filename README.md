# BD EpiCenter middleware

Spring Boot **4.2.0**, Java **21**, MySQL **8.0+**, and jSerialComm. A dedicated ASTM E1381/E1394 gateway between **BD EpiCenter** and an HTTP endpoint in Mirth or your CMS.

```text
Phoenix M50 <-> existing BD connection <-> EpiCenter
                                              |
                                          RS232 / ASTM
                                              |
                                     This Spring Boot app
                                              |
                                          HTTP / JSON
                                              |
                                         Mirth / CMS
```

The application implements both requested directions:

- Receive serial ASTM, persist frames before ACK, assemble and map messages to JSON, then deliver by HTTP with a durable retry queue.
- Accept JSON orders over HTTP, persist them before returning 202, generate EpiCenter ASTM records, and transmit through an exclusive serial worker with reconnection and whole-message retries.

## Run

Use a Java 21 JDK. The Maven wrapper downloads Maven on its first run.

```powershell
.\mvnw.cmd clean verify
java -jar .\target\epicenter-middleware-0.1.0.jar
```

The default API listens at `http://127.0.0.1:8092`. The local configuration now enables **COM1**, the adapter detected on this PC on 14 December 2026. The HTTP destination starts unset. Use `SERIAL_ENABLED=false` to inspect the application without opening a serial port or transmitting queued orders.

```powershell
Invoke-RestMethod http://127.0.0.1:8092/api/v1/health
Invoke-RestMethod http://127.0.0.1:8092/api/v1/serial/ports
```

An optional packaged-application smoke test starts an isolated local instance, checks native serial enumeration and JSON order acceptance/idempotency against MySQL on `localhost:3307`, then stops that instance. It creates and removes its own uniquely named MySQL schema, keeps logs under `target/smoke`, and always keeps serial disabled. It uses the local MySQL Server 8.0 command-line client:

```powershell
.\scripts\smoke-test.ps1
```

Configure a physical connection and the actual Mirth/CMS endpoint when ready:

```powershell
$env:SERIAL_PORT = 'COM5' # Example: replace with this PC's physical adapter port.
$env:SERIAL_ENABLED = 'true'
$env:RESULTS_URL = 'http://127.0.0.1:8090/instrument/results/' # Example Mirth listener.
java -jar .\target\epicenter-middleware-0.1.0.jar
```

`RESULTS_URL` can also be your CMS HTTPS URL. Do not send the same event independently to both unless the receiving workflow accounts for duplicate delivery.

Result uploads are retained individually as complete `H` through `L` ASTM messages. A result message is sent to `RESULTS_URL` only when **every** `R` record has preliminary/final status `F`. Messages containing `P` or a missing status remain in MySQL with an HTTP job status of `WITHHELD_PRELIMINARY`; they are not sent to CMS. This also applies to previously queued preliminary messages when the HTTP worker claims them. A later final upload is a separate message and is delivered once its relational rows are ready. A changed final upload is treated as a correction and receives a distinct event ID, so CMS should use that ID for retry deduplication and the accession/isolate to update the clinical result. Already delivered historical requests cannot be recalled.

## Configuration

The source configuration is [application.properties](src/main/resources/application.properties). Settings observed in the photos are **9600 baud, 8 data bits, no parity, 1 stop bit, packed frames**. EpiCenter's COM1 is the port on the EpiCenter computer. COM3 and COM4 previously detected on this development PC were Bluetooth ports.

| Environment variable | Default / purpose |
| --- | --- |
| `SERIAL_ENABLED` | `true`; set to `false` for offline inspection |
| `SERIAL_PORT` | `COM1`, the connected adapter detected on this PC; override on other PCs |
| `RESULTS_URL` | Empty; completed messages remain queued until configured |
| `QUERIES_URL` | Optional URL for Q messages; when blank, queries are handled locally |
| `DOWNSTREAM_BEARER_TOKEN` | Optional outgoing HTTP bearer token |
| `INSTRUMENT_ID` | `EPICENTER-01`; retain a stable ID for this source |
| `SOURCE_TIMEZONE` | `Africa/Nairobi`; source timestamps remain original local strings |
| `HTTP_PORT` | `8092` |
| `HTTP_BIND_ADDRESS` | `127.0.0.1` |
| `MIDDLEWARE_API_KEY` | Optional on loopback; **required** for a network-facing bind; callers send `X-API-Key` |
| `MESSAGE_AUDIT_ENABLED` | `true`; log complete received/transformed/outgoing payloads |
| `MESSAGE_AUDIT_DIRECTORY` | `./logs`; rolling message and operational log files |
| `DATABASE_URL` | MySQL at `localhost:3307/epicenter_middleware`; creates this database if absent and uses UTC sessions |
| `DATABASE_USER`, `DATABASE_PASSWORD` | Both default to `root`, as configured for this local machine |

Spring also accepts external configuration, for example `--spring.config.additional-location=optional:file:./application-local.properties`. Do not commit real credentials or patient messages.

Flyway creates the InnoDB tables from `db/migration/mysql`. Internal queue/journal times are stored as UTC `DATETIME(6)`; original EpiCenter timestamp strings remain unchanged. H2 is retained only as a test dependency and is excluded from the runnable JAR. An existing `data/epicenter.mv.db` is preserved; its records are not automatically copied into MySQL.

To run the additional real-MySQL persistence and restart test:

```powershell
.\mvnw.cmd verify '-Dmysql.tests=true'
```

This test creates/removes only its own `epicenter_test_<UUID>` schema. Optional test environment overrides are `MYSQL_TEST_SERVER` (default `jdbc:mysql://localhost:3307`), `MYSQL_TEST_USER` and `MYSQL_TEST_PASSWORD` (both default `root`).

## API

| Method | Endpoint | Purpose |
| --- | --- | --- |
| POST | `/api/v1/orders` | Queue an order or a positive query reply |
| POST | `/api/v1/portal-orders` | Save a full client portal order for exact-accession LIS queries |
| POST | `/api/v1/portal-orders/test` | Save an isolated test order; serial transmission stays disabled |
| GET | `/api/v1/portal-orders/{visitUuid}` | Inspect intake status, processed flag and missing mappings |
| PUT | `/api/v1/portal-orders/{visitUuid}/test-transmission` | Explicitly enable or disable one mapped test order |
| PUT | `/api/v1/portal-test-mappings/{cmsTestId}` | Register a verified EpiCenter test and specimen code |
| GET | `/api/v1/orders/{orderId}` | Inspect stored JSON, generated ASTM and delivery state |
| GET | `/api/v1/results/{eventId}` | Inspect a received raw message and its delivery job |
| GET | `/api/v1/results/{eventId}/relations` | Inspect linked ASTM patient, order, result, comment and query rows |
| GET | `/api/v1/jobs?channel=HTTP&limit=50` | Inspect HTTP jobs (`SERIAL` for orders) |
| GET | `/api/v1/jobs/{jobId}/attempts` | Inspect attempt history |
| GET | `/api/v1/jobs/{jobId}/payload` | Inspect the persisted exact HTTP body or generated ASTM text |
| POST | `/api/v1/jobs/{jobId}/reprocess` | Requeue a failed/review job |
| POST | `/api/v1/queries/{eventId}/no-data` | Explicit no-information ASTM reply |
| GET | `/api/v1/health` | App, serial connection and queue status |
| GET | `/api/v1/serial/ports` | Enumerate local serial ports |
| GET | `/api/v1/field-map` | Inspect the active field map |

See [HTTP contracts and examples](docs/http-api.md) and [examples/order.json](examples/order.json).

For the complete queue, serial ACK, result parsing, and CMS delivery path, see [order and result flow](docs/flow-walkthrough.md).

Received ASTM messages also populate [relational patient/order/result tables](docs/relational-astm.md) in MySQL, linked by message ID and parent row IDs. New CMS HTTP payloads read their mapped patient, order, and result values from these tables.

The production [portal order query workflow](docs/portal-orders.md) accepts the full CMS JSON, stores relational patient/panel rows, and answers exact accession queries when all test mappings are verified. The [separate simulator API](simulator/README.md) remains available for isolated tests.

Ten synthetic portal orders have been [seeded for local query testing](docs/test-portal-orders.md). They remain isolated until a verified test mapping exists and each order is explicitly enabled.

Full message tracing is available in `logs/messages.jsonl` and the separate `logs/workflow.jsonl`: raw EpiCenter ASTM, transformed result JSON, the exact outgoing HTTP body, each response/retry, incoming orders and generated outbound ASTM. Operational messages go to `logs/application.log`. See [message logging and correlation](docs/message-logging.md) for stages, retention, configuration and inspection commands.

## Folder structure

```text
src/main/java/com/phinix/middleware/
  astm/         Frame codec, delimiters, field map, protocol state machine
  audit/        Correlated payload logging and committed message events
  serial/       jSerialComm transport and reconnecting single-owner actor
  results/      EpiCenter message parser, structured result models, inspection API
  orders/       JSON order contract, ASTM encoder, idempotent acceptance API
  portal/       Full CMS intake, verified code mappings, automatic accession query replies
  queries/      Explicit negative query reply API
  delivery/     JSON envelope and HTTP delivery worker
  queue/        Persistent inbox/outbox, frame journal, attempts, replay API
  operations/   Health, serial port inventory and active mapping API
  config/       Typed settings, API access and configuration validation
  shared/       Common hashing and HTTP error handling
src/main/resources/db/migration/
src/test/java/com/phinix/middleware/
```

## Delivery guarantees and operating limits

- **At least once**, not exactly once. Every HTTP event carries a stable `eventId` and `Idempotency-Key`. The receiver must deduplicate it and return 2xx only after durable acceptance. Network errors, 408, 429 and 5xx retry; other non-2xx responses enter `REVIEW`.
- An exact retransmission of a complete ASTM message is deduplicated by source ID and normalized raw-message SHA-256. A changed header or result is a distinct event; the CMS must apply its specimen/result version rules. Never deduplicate by accession alone.
- Serial `TRANSPORT_ACKNOWLEDGED` means all frames were acknowledged and EOT was sent. EpiCenter may still reject message content later; inspect its LIS error log. An interrupted transmission is retried in full, and prior remote receipt can be uncertain.
- Serial orders preserve queue order per accession. An earlier delayed or `REVIEW` order blocks later orders for that accession; unrelated accessions can proceed. Resolve and retry the earlier order before proceeding with its successors. HTTP results may arrive out of order after retries; the receiver must use source timestamps/status and its correction rules.
- Run **one application instance for one EpiCenter port/database**. A MySQL advisory lock rejects a second instance before startup recovery can touch active work. If the database restarts and that lock connection is lost, health becomes `DEGRADED` and queue writes stop; restart the middleware to reacquire ownership and recover interrupted jobs. No in-memory queue is the sole copy of an accepted message.
- Partial sessions are retained for inspection and marked interrupted after restart. They are never posted as results. Completed messages remain deliverable even if their closing EOT is lost.
- Default retries stop at 20 delivery attempts and move to `REVIEW`. Manual reprocessing renews the retry budget while retaining attempt history. There is no automatic deletion/retention job; plan MySQL storage and consistent database backups. InnoDB's `innodb_flush_log_at_trx_commit=1` is required for commit-before-ACK durability; this local server was verified with that setting.
- HTTP reprocessing parses retained ASTM using the **current** mappings. Serial replay uses the originally generated ASTM. Changes to an order require a new `orderId`; replay of an acknowledged order requires explicit `allowDuplicate=true`.
- The current wire profile is **printable ASCII** with CR/CRLF records. Unsupported characters and delimiter injection in orders are rejected. This implementation does not implement BDMODEM, direct-M50 behavior, cancellation workflows, TLS on the serial link or clinical interpretation of susceptibility values.

Read [EpiCenter setup](docs/epicenter-setup.md) and [protocol and persistence design](docs/protocol-and-recovery.md) before connecting. Automated tests simulate the peer; actual EpiCenter interoperability, code mappings and result-release workflow still need validation on the laboratory's installation.

## References

- Supplied **BD L-005933(25), August 2022**: general/EpiCenter protocol and workflow sections 4-8; field addresses pp. 18-20; examples pp. 36-42; simulator p. 35. The direct Phoenix M50 appendix is a separate interface profile.
- [Spring Boot 4.2 requirements](https://docs.spring.io/spring-boot/4.2/system-requirements.html).
- [jSerialComm documentation](https://fazecast.github.io/jSerialComm/).
- [ASTM E1381 transport example from Cepheid](https://infomine.cepheid.com/sites/default/files/2025-02/302-2261%2C%20Rev.%20F%20LIS%20Protocol%20Specification.pdf), used to cross-check generic framing/handshake behavior; this does not replace the BD-specific profile or the applicable ASTM specifications.
