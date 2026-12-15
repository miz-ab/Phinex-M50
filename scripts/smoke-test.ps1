param([string]$JavaHome = $env:JAVA_HOME)
$ErrorActionPreference = 'Stop'
$projectDirectory = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$jarPath = Join-Path $projectDirectory 'target\epicenter-middleware-0.1.0.jar'
if (-not (Test-Path -LiteralPath $jarPath)) { throw 'Build the application with .\mvnw.cmd verify first.' }
if ([string]::IsNullOrWhiteSpace($JavaHome)) { throw 'Set JAVA_HOME to a Java 21 JDK.' }
$javaExecutable = Join-Path $JavaHome 'bin\java.exe'
$smokeDirectory = Join-Path $projectDirectory ('target\smoke\' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $smokeDirectory -Force | Out-Null
$stdoutPath = Join-Path $smokeDirectory 'stdout.log'
$stderrPath = Join-Path $smokeDirectory 'stderr.log'
$smokeSchema = 'epicenter_smoke_' + [Guid]::NewGuid().ToString('N')
$mysqlClient = Join-Path $env:ProgramFiles 'MySQL\MySQL Server 8.0\bin\mysql.exe'
if (-not (Test-Path -LiteralPath $mysqlClient)) { throw 'MySQL command-line client was not found at the local MySQL Server 8.0 installation.' }
$mysqlUser = if ($env:DATABASE_USER) { $env:DATABASE_USER } else { 'root' }
$mysqlPassword = if ($env:DATABASE_PASSWORD) { $env:DATABASE_PASSWORD } else { 'root' }
function Invoke-SmokeSql([string]$Sql) {
    $previousPassword = $env:MYSQL_PWD
    try {
        $env:MYSQL_PWD = $mysqlPassword
        & $mysqlClient --protocol=TCP --host=localhost --port=3307 "--user=$mysqlUser" --batch --skip-column-names "--execute=$Sql"
        if ($LASTEXITCODE -ne 0) { throw 'MySQL smoke-test schema operation failed.' }
    } finally {
        if ($null -eq $previousPassword) { Remove-Item Env:\MYSQL_PWD -ErrorAction SilentlyContinue }
        else { $env:MYSQL_PWD = $previousPassword }
    }
}
$databaseUrl = 'jdbc:mysql://localhost:3307/' + $smokeSchema + '?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&preserveInstants=true&sslMode=DISABLED&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=10000'
$portReservation = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, 0)
$portReservation.Start()
$smokePort = $portReservation.LocalEndpoint.Port
$portReservation.Stop()
$baseUrl = 'http://127.0.0.1:' + $smokePort
$headers = @{ 'X-API-Key' = 'local-smoke-test' }
$arguments = @('-jar', ('"' + $jarPath + '"'), '--server.address=127.0.0.1', ('--server.port=' + $smokePort),
    '--middleware.serial.enabled=false', '--middleware.delivery.results-url=', '--middleware.delivery.queries-url=',
    '--middleware.api-key=local-smoke-test', ('"--middleware.audit.directory=' + (Join-Path $smokeDirectory 'logs') + '"'),
    ('"--spring.datasource.url=' + $databaseUrl + '"'))
$smokeProcess = $null
$createdSchema = $false
try {
    Invoke-SmokeSql ('CREATE DATABASE ' + $smokeSchema + ' CHARACTER SET utf8mb4 COLLATE utf8mb4_bin')
    $createdSchema = $true
    $smokeProcess = Start-Process -FilePath $javaExecutable -ArgumentList $arguments -WorkingDirectory $projectDirectory `
        -WindowStyle Hidden -PassThru -RedirectStandardOutput $stdoutPath -RedirectStandardError $stderrPath
    $deadline = [DateTime]::UtcNow.AddSeconds(30)
    $health = $null
    while ([DateTime]::UtcNow -lt $deadline) {
        $smokeProcess.Refresh()
        if ($smokeProcess.HasExited) {
            Get-Content -LiteralPath $stdoutPath -Tail 20
            Get-Content -LiteralPath $stderrPath -Tail 10
            throw 'Smoke-test application exited before becoming ready.'
        }
        try { $health = Invoke-RestMethod -Uri ($baseUrl + '/api/v1/health') -Headers $headers -TimeoutSec 1; break }
        catch { Start-Sleep -Milliseconds 200 }
    }
    if ($null -eq $health -or $health.application -ne 'UP') { throw 'Health check failed.' }
    if ($health.serial.enabled -ne $false) { throw 'Smoke test must never enable the instrument port.' }
    $ports = Invoke-RestMethod -Uri ($baseUrl + '/api/v1/serial/ports') -Headers $headers -TimeoutSec 5
    $exampleOrder = Get-Content -LiteralPath (Join-Path $projectDirectory 'examples\order.json') -Raw
    $accepted = Invoke-RestMethod -Method Post -Uri ($baseUrl + '/api/v1/orders') -Headers $headers `
        -ContentType 'application/json' -Body $exampleOrder -TimeoutSec 5
    if ($accepted.job.status -ne 'QUEUED' -or $accepted.duplicate -ne $false) { throw 'Order was not durably queued.' }
    if (-not $accepted.order.rawAstm.Contains('P|1||DEMO-PAT-001')) { throw 'EpiCenter patient mapping was not applied.' }
    $duplicate = Invoke-RestMethod -Method Post -Uri ($baseUrl + '/api/v1/orders') -Headers $headers `
        -ContentType 'application/json' -Body $exampleOrder -TimeoutSec 5
    if ($duplicate.duplicate -ne $true -or $duplicate.job.id -ne $accepted.job.id) { throw 'Order idempotency failed.' }
    $storedPayload = Invoke-RestMethod -Uri ($baseUrl + '/api/v1/jobs/' + $accepted.job.id + '/payload') -Headers $headers -TimeoutSec 5
    if ($storedPayload.body -ne $accepted.order.rawAstm) { throw 'Stored payload inspection failed.' }
    $messageLogPath = Join-Path $smokeDirectory 'logs\messages.jsonl'
    $messageEntries = @(Get-Content -LiteralPath $messageLogPath | ForEach-Object { $_ | ConvertFrom-Json })
    if (-not ($messageEntries.stage -contains 'ORDER_JSON_RECEIVED') -or -not ($messageEntries.stage -contains 'ORDER_ASTM_GENERATED')) {
        throw 'Accepted order payload logging failed.'
    }
    $operationalLog = Get-Content -LiteralPath (Join-Path $smokeDirectory 'logs\application.log') -Raw
    if ($operationalLog.Contains('DEMO-PAT-001')) { throw 'Full payload unexpectedly appeared in operational log.' }
    [pscustomobject]@{
        Application = 'PASS'
        SerialEnabled = $health.serial.enabled
        DetectedPortNames = (@($ports) | ForEach-Object { $_.name }) -join ', '
        OrderState = $accepted.job.status
        OrderIdempotency = 'PASS'
        Database = 'MySQL localhost:3307 (isolated temporary schema)'
        MessageLogging = 'PASS (JSON lines, separate payload file)'
        StoredPayloadApi = 'PASS'
        Logs = $smokeDirectory
    }
} finally {
    if ($null -ne $smokeProcess) {
        $smokeProcess.Refresh()
        if (-not $smokeProcess.HasExited) { Stop-Process -Id $smokeProcess.Id -Force }
    }
    if ($createdSchema -and $smokeSchema -match '^epicenter_smoke_[0-9a-f]{32}$') {
        Invoke-SmokeSql ('DROP DATABASE ' + $smokeSchema)
    }
}
