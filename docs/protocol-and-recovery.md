# ASTM transport and recovery

## Ownership

One serial actor owns the port, reads control bytes, handles incoming frames and writes every outgoing byte. HTTP request threads never write to the serial device. When EpiCenter is transmitting, outbound orders remain queued. Incoming ENQ contention during our establishment yields to EpiCenter, then retries the host transmission after the contention backoff.

The connection supervisor retries failed opens and disconnected ports with capped exponential backoff (2 seconds initially, 60 seconds maximum). Ten seconds of healthy connection resets that backoff. Database/API startup is independent of serial availability. A misconfigured or unplugged port appears in health status; queued orders remain persisted.

## Frames and sessions

```text
EpiCenter                         Middleware
  ENQ ---------------------------->
      <----------------------------- ACK (receive session persisted)
  STX FN TEXT ETB/ETX CS CR LF ---->
      validate checksum + sequence
      commit frame / completed inbox message + HTTP job
      <----------------------------- ACK
  ... next frame ...
  EOT ---------------------------->
```

Checksum is the low 8 bits of the byte sum from the frame number through ETB/ETX inclusive, encoded as two hexadecimal ASCII characters. STX, checksum digits and trailing CR/LF are excluded. Frame text defaults to at most 240 bytes; sequence starts at 1 and wraps through 7 to 0. A lost ACK causes the preceding identical frame to be acknowledged again without appending it twice. Different bytes with the same unexpected frame number receive NAK.

The codec handles byte-by-byte input, frame fragmentation, coalesced reads and CRLF inside logical text. Packed records can cross frame boundaries. Unpacked messages can place each record in a separate frame; the receiver also tolerates ETX at individual record boundaries and waits for the logical L terminator before publishing. Sender output marks intermediate message frames ETB and the final frame ETX, with records separated by CR.

Defaults are 15 seconds for sender ACK, 30 seconds for receive inactivity, 10 seconds after establishment NAK, 20 seconds host contention backoff, and six attempts for a rejected frame/establishment. These are configurable commissioning values; verify them against the applicable ASTM specification and the installed BD profile. A sender ACK timeout ends the current session and schedules a whole-message retry. A frame NAK resends the identical frame within the current session up to the limit.

If a receive-frame transaction fails, the application sends NAK and does not advance its frame number/assembly state. Frames are ACKed only after their database commit returns. Logical errors are handled after physical receipt, matching the distinction described in BD manual section 5.6: invalid complete messages enter `REVIEW` with their raw data retained.

## Storage

Flyway creates these tables:

| Table | Purpose |
| --- | --- |
| `receive_session` | Session start/end, complete/aborted/interrupted state |
| `receive_frame` | Original numbered wire frames in session order |
| `inbox_message` | Complete ASTM text, source ID, fingerprint, query correlation |
| `outbound_order` | Original JSON and generated ASTM snapshot |
| `delivery_job` | Persistent delivery/retry state for HTTP or serial |
| `delivery_attempt` | Attempt timing, outcome and non-PHI error summary |

Production storage uses MySQL InnoDB tables. Database transactions atomically persist a completed inbox message and its delivery job along with the completing frame. Order acceptance stores the request, ASTM and serial job in one transaction. Operational timestamps use UTC `DATETIME(6)` and JDBC UTC values; the source instrument's local timestamp text is retained separately. InnoDB must use `innodb_flush_log_at_trx_commit=1` for durable acknowledgment. The COM port remains the serial actor's exclusive responsibility.

A dedicated connection holds a MySQL advisory lock for this database. A second process is rejected before queue recovery. Ownership is checked before journal and queue writes. If the lock connection is lost, processing fails closed and the middleware must be restarted to reacquire ownership. The dedicated connection uses one slot in the configured five-connection pool.

On process restart, unfinished delivery attempts are marked interrupted, their jobs return to retry, and open receive sessions become interrupted. Previously accepted frames stay available in the journal. An incomplete logical message is not reconstructed and posted after restart: the peer must retransmit the whole message. A message already completed before an interrupted session remains queued for delivery.

## Retry semantics

```text
QUEUED -> PROCESSING -> DELIVERED                 (HTTP)
                    -> TRANSPORT_ACKNOWLEDGED    (serial)
                    -> RETRY -> PROCESSING
                    -> REVIEW
```

Network failures, HTTP 408/429/5xx, failed serial sessions and startup-interrupted deliveries enter retry. Backoff starts at 2 seconds and doubles to a 10-minute cap, with a default maximum of 20 attempts. Logical parsing errors, other HTTP status failures and exhausted jobs enter review. Raw inbox messages are parsed and saved independently of HTTP delivery, including when no destination is configured. Only `READY` results can be claimed for HTTP delivery; if no HTTP URL is configured, no HTTP jobs are claimed.

HTTP processing has an expiring ownership lease, longer than the request timeout. Serial ownership is not reclaimed while its actor is alive; one long ASTM transfer cannot be taken by another worker. Each claim has a fresh ownership token; transitions compare it and the attempt number so stale completion cannot overwrite a newer attempt, including after a manual retry cycle.

Serial order creation has a monotonic queue number. An earlier non-acknowledged order blocks later orders for the same accession, even when it is in backoff or operator review. Other accessions can proceed. HTTP result delivery does not promise order; the receiving CMS must evaluate source timestamps, preliminary/final status and its result-version rules.

These guarantees remain **at least once**. A remote receiver can accept bytes or JSON and lose its reply before the sender sees it. HTTP retries retain their event ID; the receiver must deduplicate. A serial retry repeats the whole original message as required by BD section 6.2.3. Serial acknowledgment is transport receipt, never proof that the logical order was applied to the EpiCenter database.

No retry can make an order automatically clinically valid. The gateway does not reinterpret S/I/R results, select organisms, finalize panels or resolve EpiCenter errors. It preserves data and exposes state for the CMS/operator to handle.

## Test coverage

The tests include a known checksum vector, frame splitting and number rollover, packed/unpacked and CRLF inputs, repeated frames, corrupt checksums, unexpected sequence numbers, commit-before-ACK failure, receive timeout, interrupted partial messages, frame NAK retries, establishment backoff, contention, sender timeout, HTTP retry/idempotency, duplicate order/conflict behavior, initial connection failure, mid-order disconnect/reconnect, query replies, API authentication/validation, and file-database reopen/recovery using test-only H2. An additional opt-in test uses the real local MySQL server to verify its migrations, long-text/frame storage, UTC timestamps, exclusive ownership and restart recovery.

Production commissioning still requires a physical RS232 adapter/cable, actual EpiCenter messages and its configured field/code maps. BD manual section 9 describes a BD-provided simulator that may be available through the vendor; the application tests do not depend on having it.
