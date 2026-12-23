param(
    [string]$BaseUrl = 'http://127.0.0.1:8092',
    [string]$ApiKey = '',
    [switch]$GenerateOnly
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$outputPath = Join-Path $repoRoot 'examples\test-portal-orders.json'
$names = @('ALPHA', 'BRAVO', 'CHARLIE', 'DELTA', 'ECHO', 'FOXTROT', 'GOLF', 'HOTEL', 'INDIA', 'JULIET')
$orders = @()

for ($index = 1; $index -le 10; $index++) {
    $number = '{0:D2}' -f $index
    $patientNumber = '{0:D6}' -f $index
    $visitNumber = 100 + $index
    $patientUuidNumber = 200 + $index
    $visitId = '00000000-0000-4000-8000-{0:D12}' -f $visitNumber
    $patientUuid = '00000000-0000-4000-8000-{0:D12}' -f $patientUuidNumber
    $sampleId = if ($index -eq 1) { 'BA3490QEVOI' } else { 'BA3490TST' + $number }
    $patientId = 'TSTPAT' + $patientNumber
    $firstName = 'TEST' + $number
    $lastName = $names[$index - 1]
    $collectedAt = '2026-12-23 {0:D2}:00:00' -f (8 + $index)

    $orders += [ordered]@{
        visitInfo = [ordered]@{
            uuid = $visitId
            webPatientUuid = $patientUuid
            webFullName = "$firstName $lastName"
            invoiceType = 'forCredit'
            webSampleId = $sampleId
            webCsOrFsNumber = $sampleId
            webLocation1 = 'TEST'
            webUrgencyCategory = 'Routine'
            webCurrentStatus = 'Ordered'
            webIsUrgentOrder = '0'
            deleted = $null
        }
        patientInfo = [ordered]@{
            uuid = $patientUuid
            webPatientId = $patientId
            webFirstName = $firstName
            webMiddleName = $null
            webLastName = $lastName
            webAgeOrDateOfBirth = '19900101120000'
            webSex = if ($index % 2 -eq 0) { 'FEMALE' } else { 'MALE' }
            webSampleId = $sampleId
        }
        panelArray = @([ordered]@{
            visitUuid = $visitId
            orderPatientId = $patientId
            test_id = '246abc27-53ad-4b6a-9686-a977d404dd2d'
            webPanelName = 'Culture Body Fluid'
            webPanelShortName = 'CUL BF'
            webPanelNumber = '509'
            webDepartment = 'MICRO 1'
            webSampleId = $sampleId
            webSampleTube = 'Sterile screw-cap container (avoid swab where fluid volume permits)'
            webChargeCode = '5194'
            webStat = '0'
            phlebotomyCollectedAt = $collectedAt
            test_declined = '0'
            status = 'Ordered'
            deleted = $null
        })
        pathologyArray = @()
        wellness = @()
        abnDetails = @([ordered]@{
            abnReferralSampleType = 'Sterile screw-cap container (avoid swab where fluid volume permits)'
            abnTestPrioritizingCategory = 'Routine'
            abnPanelChargeCode = '5194'
            webPanelName = 'Culture Body Fluid'
            webPanelShortName = 'CUL BF'
        })
        oracleReInterface = $false
    }
}

$orders | ConvertTo-Json -Depth 20 | Set-Content -LiteralPath $outputPath -Encoding utf8
Write-Host "Generated 10 synthetic portal orders: $outputPath"
if ($GenerateOnly) { return }

$headers = @{}
if ($ApiKey) { $headers['X-API-Key'] = $ApiKey }
$results = @()
foreach ($order in $orders) {
    $body = $order | ConvertTo-Json -Depth 20 -Compress
    $receipt = Invoke-RestMethod -Method Post -Uri "$BaseUrl/api/v1/portal-orders/test" -Headers $headers -ContentType 'application/json' -Body $body
    if (-not $receipt.testOrder -or $receipt.transmissionEnabled) {
        throw "Unexpected transmission state for $($order.visitInfo.webSampleId)"
    }
    $results += [pscustomobject]@{
        Accession = $receipt.accession
        Status = $receipt.status
        TestOrder = $receipt.testOrder
        TransmissionEnabled = $receipt.transmissionEnabled
        Duplicate = $receipt.duplicate
    }
}
$results | Format-Table -AutoSize
