import java.io.*;
import com.lowagie.text.*;
import com.lowagie.text.pdf.*;

public class BuildGuide {
  static Document doc;
  static final java.awt.Color INK = new java.awt.Color(28,43,53);
  static final java.awt.Color TEAL = new java.awt.Color(0,104,112);
  static final java.awt.Color GRAY = new java.awt.Color(91,103,113);
  static Font font(float s, int style, java.awt.Color c) { return new Font(Font.HELVETICA,s,style,c); }
  static Font body = font(10,Font.NORMAL,INK);
  static void p(String s) throws Exception { Paragraph p = new Paragraph(s,body); p.setLeading(14); p.setSpacingAfter(8); doc.add(p); }
  static void small(String s) throws Exception { Paragraph p = new Paragraph(s,font(8,Font.NORMAL,GRAY)); p.setLeading(11); p.setSpacingAfter(7); doc.add(p); }
  static void h(String s) throws Exception { Paragraph p = new Paragraph(s,font(12,Font.BOLD,TEAL)); p.setSpacingBefore(8); p.setSpacingAfter(7); doc.add(p); }
  static void title(String n,String s,String sub) throws Exception { small("BD / MIRTH CONNECT / CMS     |     SETUP GUIDE v1.0     |     11 DEC 2026"); Paragraph p = new Paragraph(n+"  "+s,font(24,Font.BOLD,INK)); p.setLeading(28); p.setSpacingAfter(10); doc.add(p); p(sub); }
  static void box(String heading,String text) throws Exception { PdfPTable t = new PdfPTable(1); t.setWidthPercentage(100); PdfPCell c = new PdfPCell(); c.setBackgroundColor(new java.awt.Color(239,247,247)); c.setBorderColor(new java.awt.Color(207,225,225)); c.setPadding(11); Paragraph p = new Paragraph(heading,font(10,Font.BOLD,TEAL)); p.setSpacingAfter(5); c.addElement(p); Paragraph b = new Paragraph(text,body); b.setLeading(14); c.addElement(b); t.addCell(c); t.setSpacingAfter(10); doc.add(t); }
  static void code(String s) throws Exception { PdfPTable t=new PdfPTable(1); t.setWidthPercentage(100); PdfPCell c=new PdfPCell(new Phrase(s,new Font(Font.COURIER,8.5f,Font.NORMAL,INK))); c.setPadding(10); c.setBackgroundColor(new java.awt.Color(246,248,249)); c.setBorder(Rectangle.NO_BORDER); t.addCell(c); t.setSpacingAfter(9); doc.add(t); }
  static void table(String[] heads,String[][] rows,float[] widths) throws Exception { PdfPTable t=new PdfPTable(widths); t.setWidthPercentage(100); t.setHeaderRows(1); t.setSplitRows(false); for(String s:heads){ PdfPCell c=new PdfPCell(new Phrase(s,font(9,Font.BOLD,java.awt.Color.WHITE))); c.setBackgroundColor(TEAL); c.setPadding(7); c.setBorderColor(java.awt.Color.WHITE); t.addCell(c); } for(String[] row:rows) for(String s:row){PdfPCell c=new PdfPCell(new Phrase(s,font(9,Font.NORMAL,INK))); c.setPadding(7); c.setLeading(0,1.25f); c.setBorderColor(new java.awt.Color(219,226,229)); t.addCell(c);} t.setSpacingAfter(9); doc.add(t); }
  static void step(String n,String text) throws Exception { p(n+".  "+text); }
  static void page() throws Exception { doc.newPage(); }
  public static void main(String[] args) throws Exception {
    doc=new Document(PageSize.A4,42,42,35,42);
    PdfWriter writer=PdfWriter.getInstance(doc,new FileOutputStream(args[0]));
    writer.setPageEvent(new PdfPageEventHelper(){public void onEndPage(PdfWriter w,Document d){ PdfContentByte cb=w.getDirectContent(); cb.setColorStroke(new java.awt.Color(215,223,227)); cb.moveTo(42,31); cb.lineTo(553,31); cb.stroke(); ColumnText.showTextAligned(cb,Element.ALIGN_LEFT,new Phrase("BD instrument integration | Planning guide; model to be confirmed",font(7,Font.NORMAL,GRAY)),42,20,0); ColumnText.showTextAligned(cb,Element.ALIGN_RIGHT,new Phrase(""+w.getPageNumber(),font(8,Font.NORMAL,GRAY)),553,20,0); }});
    doc.addTitle("BD Instrument - Mirth Connect - CMS | Integration Guide"); doc.addAuthor("Integration planning guide"); doc.open();

    title("01","How it works","A short implementation plan based on BD document L-005933, revision 25 (August 2022), and the Mirth installation on this PC.");
    box("First identify the instrument","This manual covers several BD models. The machine model and software version are still unconfirmed. Use the matching row on page 2 before changing settings. This guide defines the architecture; it does not install an interface.");
    h("The communication model");
    p("Mirth acts as the Laboratory Information System (LIS) from the machine's perspective. The machine exchanges ASTM E1381 sessions carrying ASTM E1394 records. Mirth maps those records to your CMS API. The CMS can receive results and send only the orders, demographics or queries supported by that model. [1, pp. 5-6; Appendix E]");
    code("MACHINE <---- ASTM / RS232 or supported TCP ----> MIRTH\nMIRTH   <------------ HTTP(S) / JSON -----------> CMS\n\nResults: machine -> Mirth -> CMS\nOrders / query replies: CMS -> Mirth -> machine");
    h("Two implementation choices");
    table(new String[]{"Choice","What is needed"},new String[][]{
      {"A. Direct in Mirth","Compatible ASTM E1381 extension; a Serial Connector for RS232; ASTM E1394 parser or data type. Verify availability and licensing with the supplier. [2]"},
      {"B. Local ASTM adapter","A separate service owns the serial/TCP connection, handles ASTM sessions and exchanges HTTP messages with Mirth. Its ASTM logic and persistent queue must be implemented or supplied."}
    },new float[]{1,3});
    p("This PC has Mirth Connect 4.5.2 installed at C:\\Program Files\\Mirth Connect. HTTP, TCP and JSON components were found; no ASTM or serial extension folders were found. Confirm the loaded extensions in Administrator. The example channels on page 3 use choice B.");
    h("Why the adapter or extension matters");
    p("An ASTM exchange typically uses ENQ -> ACK, one or more numbered/checksummed frames with ACK/NAK, then EOT. It also needs timeouts, retransmission and bidirectional session control. A USB serial adapter or serial-to-Ethernet converter carries bytes; it does not implement this protocol. Basic TCP framing and HL7 MLLP alone do not provide ASTM session handling. [1, pp. 12-15, 115-116; 2]");

    page();
    title("02","Connect the machine","Use the instrument's LIS connection. A network socket used by BD EpiCenter is not automatically a direct LIS socket.");
    h("Common setup sequence");
    step("1","Record the model, software version and current LIS settings. Identify whether this is a direct machine connection or an existing EpiCenter connection.");
    step("2","For serial models, connect the LIS RS232 port to the interface PC using the correct BD cable/pinout. The manual specifies pins 2, 3 and 5. Confirm crossover requirements; BD MAX explicitly requires a null-modem connection. Add a USB-to-RS232 adapter if the PC has no COM port. [1, pp. 5, 117, 135]");
    step("3","Match both ends: baud, data bits, parity, stop bits and packed/unpacked framing. Record the actual Windows COM port. Only one service should open that port.");
    step("4","Enable LIS where available; select ASTM E1381 if a protocol choice exists. Choose the result-upload policy with the lab. Unsolicited means automatic push; solicited means the interface must request results.");
    h("Model-specific starting points from the manual");
    table(new String[]{"Model / section","Connection and settings to check"},new String[][]{
      {"Phoenix 100 / M50\n14.3, pp. 77-79","RS232; default 9600, 8 data bits, no parity, 1 stop bit (8N1); packed frames. Choose Send On Finalization if only finalized panels should upload. Changing communication parameters reboots the instrument."},
      {"MGIT 960\n14.1, p. 61","RS232; default 9600 8N1; enable LIS. Default upload is unsolicited; packed frames enabled."},
      {"BACTEC FX\n14.4, pp. 89-95","Configuration > LIS. Enable LIS; use ASTM 1381 instead of the documented BDMODEM default. Default serial: 9600 8N1. For automatic uploads, disable LIS Solicited Results and enable Upload Pos Result if required."},
      {"ProbeTec / Viper\n14.2, pp. 68-70","RS232; default 9600 8N1. ProbeTec needs Specimen Tracking/Accession Barcoding. Check actual upload mode. Viper LT has a separate Enable LIS Download option."},
      {"BD MAX\n14.6, pp. 117-122","RS232 COM1 only on the instrument; null-modem cable. ADMIN > Configuration > External Devices > LIS. Default 9600, 8 data bits, ODD parity, 1 stop bit. Enable required result types and choose solicited/unsolicited."},
      {"Innova\n14.5, pp. 102-103","Native TCP client. Its CSV configuration holds the LIS server IP/port and interface selection. Select BD ASTM. It requests orders when scanning a container; it rejects unsolicited LIS data and LIS-originated queries."}
    },new float[]{1,3});
    small("These are manual defaults and proposed choices, not observed machine settings. For EpiCenter, use sections 7-8 and confirm its installed interface options. Verify the model/version before adopting any row.");

    page();
    title("03","Configure Mirth","Proposed channels for a local ASTM adapter. All ports and URL paths below are examples to configure, not existing endpoints.");
    box("Separate machine transport from CMS delivery","The adapter validates ASTM frames and durably retains incoming data before acknowledging receipt according to the protocol. Mirth stores/processes messages and handles CMS delivery. ASTM ACK confirms transport receipt; it does not prove CMS storage or clinical acceptance. [1, p. 12]");
    h("Channel 1 - Machine results to CMS");
    table(new String[]{"Setting","Example"},new String[][]{
      {"Source","HTTP Listener; 127.0.0.1:8090; base context /instrument/results/; POST; Plain Body; JSON inbound data type."},
      {"Input / mapping","Adapter submits a complete result message as JSON, including source identifiers and original ASTM text. Validate identifiers; map instrument codes to CMS codes; retain all result records."},
      {"Destination","HTTP Sender; POST https://<cms-host>/api/lab/results; Content-Type: application/json; CMS authentication header; finite timeout (example: 30 seconds)."},
      {"Delivery policy","Use persistent message storage and destination queuing. Add response handling so only the agreed successful CMS response counts as delivered. Retry network failures/5xx; hold invalid or unmapped messages for review."}
    },new float[]{1,3});
    h("Channel 2 - CMS orders to machine");
    table(new String[]{"Setting","Example"},new String[][]{
      {"Source","HTTP Listener on an IP reachable by CMS, port 8091; base context /api/lab/orders/; POST JSON. Authenticate requests and restrict network access."},
      {"Destination","HTTP Sender -> http://127.0.0.1:8092/orders/ on the adapter. The adapter validates model-specific fields, queues the command and sends ASTM H/P/O/L records when the link is available."},
      {"Response","Return an acceptance ID after durable acceptance, not a claim that the machine has applied the order. Track queued, transmitted and rejected/application-verified states separately."}
    },new float[]{1,3});
    h("Queries and machine status");
    p("For machine-originated Q records, the adapter must obtain the matching order/demographics from a prepared local order cache or a dedicated Mirth-to-CMS lookup route, then return the model-specific ASTM reply. Innova's documented default query timeout is 15 seconds. Implement this route if the selected workflow needs it. [1, pp. 12, 103]");
    p("For status reporting, add an adapter -> Mirth HTTP Listener -> CMS callback channel, e.g. local port 8093, /instrument/events/, forwarding to /api/lab/order-status. This is a proposed custom API, not a built-in Mirth endpoint.");
    small("Administration uses 8080/8443; channel ports are separate. Use HTTPS for CMS traffic. For choice A, use ASTM/serial connectors instead of the adapter-facing channels; retain CMS mapping/delivery in Mirth. [2]");

    page();
    title("04","Agree the CMS contract","Mirth translates the instrument's records into the CMS schema. The following payload is an illustrative Phoenix result, not an exported machine message.");
    code("POST https://<cms-host>/api/lab/results\nContent-Type: application/json\nAuthorization: Bearer <token>\nIdempotency-Key: <stable-result-event-id>\n\n{\n  \"eventId\": \"<stable-result-event-id>\",\n  \"instrumentId\": \"PHOENIX-01\",\n  \"accession\": \"DEMO-0001\",\n  \"isolate\": \"1\",\n  \"consumableSequence\": \"123456789012\",\n  \"testCode\": \"<actual-panel-format-code>\",\n  \"resultStatus\": \"F\",\n  \"results\": [\n    {\"type\": \"ID\", \"organismCode\": \"<LIS-code>\"},\n    {\"type\": \"AST_MIC\", \"antimicrobialCode\": \"<LIS-code>\",\n     \"mic\": \"<=4\", \"unit\": \"ug/mL\", \"interpretation\": \"S\"}\n  ]\n}");
    h("Mapping rules that matter");
    p("ASTM records: H = header, P = patient, O = order/specimen, R = result, C = comment, Q = query, L = terminator. Preserve their hierarchy and repeated records. Use the selected instrument's field table rather than treating ASTM as HL7. [1, section 8; Appendix E]");
    p("Match results using accession, isolate and consumable identifiers as applicable. Phoenix and MGIT send an empty patient record: the CMS must link the specimen back to its patient. Unknown specimens should enter a review queue. [1, pp. 63, 79-83]");
    p("Keep original status and codes. For Phoenix, retain MIC strings such as <=4, >8 or 0.5/4, the supplied susceptibility interpretation, comments and resistance markers. P and F mean preliminary and final; completion alone is not finalization. Preserve source timestamps; agree the instrument timezone rather than assuming UTC. [1, pp. 5, 82-84]");
    h("The return direction");
    p("CMS posts an order to Mirth with an orderId, accession, model-specific test code and required isolate/consumable fields. Phoenix M50 ignores orders without the consumable sequence number; Phoenix 100 handles those orders differently. Finalized Phoenix panels do not accept modifications. MGIT's appendix describes result uploads and LIS result queries, not generic patient/order downloads. Innova requires query replies instead of unsolicited orders. [1, pp. 62-63, 79, 103]");
    box("HTTP success must have a defined meaning","Agree a 2xx response only after the receiving application durably stores the item. Repeated delivery of the same event ID must not create duplicate results. A genuine correction must create a new version/event and retain the original audit trail. A queued order is not yet a machine-accepted order.");

    page();
    title("05","Prepare the configuration session","Start with a known test specimen, then add the reverse direction only if the model and workflow support it.");
    h("Validation sequence");
    step("1","Verify the cable/COM port or Innova TCP endpoint. Match serial and frame settings. Capture a full ASTM exchange and confirm ENQ/ACK, frame checksums, ACK/NAK and EOT in both directions.");
    step("2","Upload a known result. Compare the machine report, raw ASTM, Mirth message and CMS record: specimen, isolate, every result, codes, MIC strings, units, interpretation, comments, status and timestamps.");
    step("3","Repeat the same upload, interrupt the CMS connection and restart the adapter/Mirth. Confirm persistent recovery and one CMS result per event. Then test a changed/finalized result and confirm that its update is retained.");
    step("4","Send a supported test order or query response. Confirm its actual appearance/association at the machine. Inspect the machine's LIS error log: physical ACK can occur before application-level rejection. Test an invalid code and an unknown specimen. [1, pp. 12, 79]");
    step("5","Have the laboratory confirm result mappings and release rules before routine use. Keep QC/orphan panels and preliminary results distinguishable from patient final reports.");
    h("Bring these details to the next session");
    table(new String[]{"Detail","To record"},new String[][]{
      {"Instrument","Exact BD model, software version, LIS enabled/options and any current EpiCenter link."},
      {"Connection","Serial cable/adapter and Windows COM port; baud/data/parity/stop bits; packed setting. For Innova: machine IP and configured LIS server IP/port."},
      {"Interface choice","Available ASTM/Serial extensions, or selected adapter service and its supported model/version."},
      {"CMS","Test base URL, API schema/authentication, order/result IDs, sample barcodes, required code mappings and timezone."},
      {"Samples","One anonymized machine report and raw ASTM upload; one supported order/query example; expected CMS result."}
    },new float[]{1,3});
    h("Sources and scope");
    small("[1] Supplied BD LIS Vendor Interface Document, L-005933(25), August 2022, 135 pages. Protocol: sections 2, 4, 6; workflow: section 5; instrument-specific settings and fields: Appendix E. Page numbers in this guide match the PDF pages. This guide summarizes the relevant sections in original wording.");
    Paragraph ref=new Paragraph(); ref.setLeading(11); Anchor link=new Anchor("[2] Mirth Connect 4.5 User Guide (publisher download)",font(8,Font.NORMAL,TEAL)); link.setReference("https://s3.amazonaws.com/downloads.mirthcorp.com/connect-user-guide/latest/mirth-connect-user-guide.pdf"); ref.add(link); ref.add(new Chunk(". Connector and extension descriptions, cross-checked with local README and extension inventory. Extension availability/licensing must be confirmed for this installation.",font(8,Font.NORMAL,GRAY))); ref.setSpacingAfter(7); doc.add(ref);
    small("Local read-only checks: Mirth startup log reports version 4.5.2; extension directory includes HTTP/TCP/JSON; mirth.properties lists 8080/8443. The model, physical connection and CMS API have not been inspected. No Mirth channels, machine settings or CMS endpoints were changed.");
    doc.close(); System.out.println("Created "+args[0]);
  }
}
