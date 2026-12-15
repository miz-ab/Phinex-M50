# EpiCenter connection preparation

The connected endpoint is **BD EpiCenter**, which already communicates with the Phoenix M50. This application implements the EpiCenter LIS profile from the general sections of L-005933(25).

## Confirm the saved settings

The photos show these settings. They show different physical-protocol selections in different pictures, so inspect the **saved** configuration before connecting.

| EpiCenter LIS parameter | Application setting / action |
| --- | --- |
| LIS communication enabled | Enable when ready to test the interface |
| Comm Port COM1 | Cable to this EpiCenter port; identify the separate port on the middleware PC |
| Baud 9600 | `middleware.serial.baud-rate: 9600` |
| Data bits 8 | `data-bits: 8` |
| Parity None | `parity: NONE` |
| Stop bits 1 | `stop-bits: 1` |
| Physical protocol | **ASTM 1381**; BDMODEM is not implemented |
| Send Packed ASTM Frames checked | `middleware.astm.packed-frames: true`; receive side handles both packed and unpacked records |
| Use CR and LF to terminate a logical record unchecked | Outgoing logical records use CR; receive side also accepts CRLF |
| Delimiters 124 / 92 / 94 / 38 | `|` field, `\` repeat, `^` component, `&` escape |
| Unsolicited Upload checked | EpiCenter can push eligible results automatically |
| Enable LIS Query checked | CMS must process QUERY events and submit correlated replies |
| Auto Upload Isolate Results = Never | Consolidated isolate results will not automatically upload; choose the intended test/isolate workflow with the lab |

Individual test/result upload settings and finalization rules also affect which messages EpiCenter sends. `Unsolicited Upload` alone does not enable all result types. Manual section 5.1 describes test uploads; section 5.2 describes consolidated isolate results.

## Cable and port

For separate PCs, use the BD-confirmed RS232 cable/pinout between EpiCenter and the middleware PC. The manual identifies transmit/receive/ground on DB9 pins 2, 3 and 5. A PC-to-PC connection normally needs crossover/null-modem wiring; confirm the actual EpiCenter port and cable rather than assuming an ordinary straight-through cable will work. Add a USB-to-**RS232** adapter if the receiving PC has no serial port; a TTL UART cable has different electrical signaling.

On 14 December 2026, this PC detected the connected adapter as COM1. The local application defaults were updated to enable that port. Previously detected COM3/COM4 were Bluetooth ports. `GET /api/v1/serial/ports` returns current port names/descriptions; verify the adapter again if moving to another PC. EpiCenter's COM1 is a separate port on its own PC. Only one program should open the receiving port at a time.

For a receive-only cable/activity check, stop the middleware so it releases the port and run:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\test-serial-connection.ps1 -Port COM1 -Seconds 60
```

Trigger one known test-result upload while the probe is listening. `RX ENQ (0x05)` demonstrates incoming ASTM enquiry bytes reaching this PC. The probe sends no ACK or other bytes, so it cannot complete an upload or prove the return path; repeat the upload with the middleware running for a complete ASTM exchange. Zero bytes during one window does not establish a cable failure. Confirm the upload was actually initiated, the selected EpiCenter LIS port and the BD cable/pinout.

The default three-wire profile uses **no hardware flow control**. Confirm it against the selected cable/interface during testing. Do not enable RTS/CTS with a cable that does not carry those signals.

## Field map and codes

The photographed installed EpiCenter **LIS Field Map** has been compared with `middleware.field-map` in `application.properties`. See [installed field map](installed-lis-field-map.md) for confirmed positions and the currently typed subset. The addresses are one-based: `record,field,repeat,component`. The application uses this map in both parsing and supported order generation.

EpiCenter's LIS codes can differ from the manual examples. Collect the actual test, organism, antimicrobial, specimen and status codes. Configure the CMS/Mirth crosswalk before releasing results or submitting real orders. The gateway preserves original codes and does not invent translations.

For an ID/AST combination panel, the manual notes that downloading an organism ID can disable the ID portion of the panel. Leave `organismCode` absent unless the laboratory's intended workflow explicitly needs it (BD manual p. 23). Do not populate an organism code merely to make an order look complete.

## Commissioning sequence

1. Start the app with serial disabled, confirm API health and set the destination to a test Mirth/CMS endpoint.
2. Connect the cable, set the actual port and enable serial. Confirm `connection: CONNECTED` and no repeated reconnect failures.
3. Upload one known, authorized test result from EpiCenter. Compare its report, raw ASTM, mapped JSON and receiving record. Include comments, MIC qualifiers, preliminary/final flags and all antimicrobial records.
4. Disconnect/reconnect the serial cable; stop/restart the application; temporarily interrupt the HTTP receiver. Verify queues recover and event IDs remain stable.
5. Submit a test JSON order. Inspect the generated ASTM, its `TRANSPORT_ACKNOWLEDGED` state and the actual EpiCenter specimen/test association. Inspect EpiCenter's LIS error log for logical errors.
6. Exercise a specimen query, a matching reply, no information available, a corrected/finalized result, duplicate delivery and a malformed code.
7. Have the laboratory confirm the mappings and release rules before routine operation.

The current test suite simulates a serial peer and downstream HTTP service. It does not certify compatibility with the installed EpiCenter version. The desktop image version shown in the photo is an Epi-server image identifier; obtain EpiCenter's application version separately if BD support needs it.
