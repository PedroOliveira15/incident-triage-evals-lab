#Requires -Version 7.4
using namespace System.Text.Json.Nodes
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true

$java = 'java'
if ($env:JAVA_HOME) {
    $binary = $IsWindows ? 'java.exe' : 'java'
    $java = Join-Path $env:JAVA_HOME "bin/$binary"
}

function Wait-ApiPort([Diagnostics.Process]$Process) {
    $timer = [Diagnostics.Stopwatch]::StartNew()
    while (!$Process.HasExited -and $timer.Elapsed.TotalSeconds -lt 45) {
        if (Test-Path -LiteralPath target/api.log) {
            $match = Select-String -LiteralPath target/api.log -Pattern 'Tomcat started on port (\d+)' |
                Select-Object -First 1
            if ($match) { return [int]$match.Matches[0].Groups[1].Value }
        }
        Start-Sleep -Milliseconds 200
    }
    throw 'API failed to start. Check target/api.log and target/api.err.log.'
}

function Read-ComparableReport([string]$Path) {
    $report = Get-Content -LiteralPath $Path -Raw | ConvertFrom-Json -AsHashtable
    if ($report.scores.failedCalls -ne 0 -or $report.scores.cases -ne 40 -or $report.predictions.Count -ne 40) {
        throw "Expected 40 successful baseline predictions in $Path."
    }
    # Timings vary by machine. Compare every ID, label, decision and non-timing metric.
    $report.scores.Remove('p95Millis')
    foreach ($prediction in $report.predictions) {
        $prediction.Remove('micros')
    }
    return $report | ConvertTo-Json -Depth 10 -Compress
}

function Test-Recommendation([string]$Summary, [string]$Category, [string]$Runbook, [string]$Reason) {
    $request = @{
        Uri = "http://127.0.0.1:$port/api/triage"
        Method = 'Post'
        ContentType = 'application/json'
        Body = @{ summary = $Summary } | ConvertTo-Json -Compress
        NoProxy = $true
        MaximumRedirection = 0
        TimeoutSec = 10
    }
    $response = Invoke-WebRequest @request
    $expected = @{
        engine = 'RULES'
        category = $Category
        runbook = $Runbook
        reason = $Reason
        humanReviewRequired = $true
    } | ConvertTo-Json -Compress
    if ($response.StatusCode -ne 200 -or $response.BaseResponse.Content.Headers.ContentType.MediaType -ne 'application/json' -or
        ![JsonNode]::DeepEquals([JsonNode]::Parse($response.Content), [JsonNode]::Parse($expected))) {
        throw "Unexpected API response for $Reason."
    }
    Write-Host "PASS | $Runbook | $Reason | human review required"
}

& $java -jar target/triage-lab.jar eval
$actual = Read-ComparableReport 'target/holdout-rules.json'
$baseline = Read-ComparableReport 'docs/results/rules.json'
if (![JsonNode]::DeepEquals([JsonNode]::Parse($actual), [JsonNode]::Parse($baseline))) {
    throw 'Packaged rules differ from the published holdout results.'
}
Write-Host 'PASS | All 40 rules predictions match the published baseline.'

$options = @{
    FilePath = $java
    ArgumentList = @(
        '-jar', 'target/triage-lab.jar', '--server.address=127.0.0.1', '--server.port=0'
    )
    Environment = @{ TRIAGE_ENGINE = $null; SPRING_APPLICATION_JSON = $null }
    RedirectStandardOutput = 'target/api.log'
    RedirectStandardError = 'target/api.err.log'
    PassThru = $true
}
if ($IsWindows) { $options.WindowStyle = 'Hidden' }
$server = Start-Process @options
try {
    $port = Wait-ApiPort $server
    Test-Recommendation 'Partner returned HTTP 429.' DEPENDENCY RATE_LIMIT SUGGESTED
    Test-Recommendation 'The customer reports an issue.' REVIEW REVIEW NEEDS_CONTEXT
    Test-Recommendation 'Contact analyst@example.invalid about HTTP 429.' REVIEW REVIEW INPUT_GUARD
} finally {
    if ($server) {
        if (!$server.HasExited) {
            $server.Kill($true)
            $server.WaitForExit()
        }
        $server.Dispose()
    }
}
