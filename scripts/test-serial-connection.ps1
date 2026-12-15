param(
    [string]$Port = 'COM1',
    [int]$BaudRate = 9600,
    [ValidateRange(1, 120)][int]$Seconds = 20
)
$ErrorActionPreference = 'Stop'
$serialProbe = New-Object System.IO.Ports.SerialPort
$serialProbe.PortName = $Port
$serialProbe.BaudRate = $BaudRate
$serialProbe.DataBits = 8
$serialProbe.Parity = [System.IO.Ports.Parity]::None
$serialProbe.StopBits = [System.IO.Ports.StopBits]::One
$serialProbe.Handshake = [System.IO.Ports.Handshake]::None
$serialProbe.DtrEnable = $false
$serialProbe.RtsEnable = $false
$serialProbe.ReadTimeout = 250
$controls = @{ 1='SOH'; 2='STX'; 3='ETX'; 4='EOT'; 5='ENQ'; 6='ACK'; 10='LF'; 13='CR'; 21='NAK'; 23='ETB'; 27='ESC' }
$counts = @{}
$receivedBytes = 0
$enquiries = 0
$highBitBytes = 0
try {
    $serialProbe.Open()
    Write-Output ("OPEN: {0}, {1} baud, 8N1, no flow control." -f $Port, $BaudRate)
    Write-Output ("Listening for {0} seconds. Trigger an EpiCenter test upload now." -f $Seconds)
    Write-Output 'Receive-only test: no ACK, commands, or other bytes are transmitted. Payload text is not displayed.'
    $timer = [System.Diagnostics.Stopwatch]::StartNew()
    while ($timer.Elapsed.TotalSeconds -lt $Seconds) {
        try {
            $value = $serialProbe.ReadByte()
            $receivedBytes++
            if ($value -ge 128) { $highBitBytes++ }
            if ($value -eq 5) { $enquiries++ }
            if ($controls.ContainsKey($value)) {
                $controlName = $controls[$value]
                if (-not $counts.ContainsKey($controlName)) { $counts[$controlName] = 0 }
                $counts[$controlName]++
                if ($value -notin @(10,13)) { Write-Output ('RX {0} (0x{1:X2}) at {2:N1}s' -f $controlName, $value, $timer.Elapsed.TotalSeconds) }
            }
        } catch [System.TimeoutException] { }
    }
    Write-Output ('SUMMARY: received={0} bytes; ENQ={1}; high-bit bytes={2}' -f $receivedBytes, $enquiries, $highBitBytes)
    if ($enquiries -gt 0) {
        Write-Output 'EpiCenter-style ENQ reached this PC. This demonstrates receive-path activity, not a complete bidirectional ASTM exchange.'
    } elseif ($receivedBytes -gt 0) {
        Write-Output 'Bytes reached this PC, but no ASTM ENQ was observed. Check the selected protocol and matching serial parameters.'
    } else {
        Write-Output 'No bytes arrived during this window. Repeat while manually uploading; this alone does not prove a cable or device failure.'
    }
} catch {
    throw ('Could not monitor {0}: {1}. Only one program can own this port; stop the middleware or terminal that has it open before using this standalone probe.' -f $Port, $_.Exception.Message)
} finally {
    if ($serialProbe.IsOpen) { $serialProbe.Close() }
    $serialProbe.Dispose()
}
