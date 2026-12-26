#Requires -Version 7.4
param(
    [ValidateSet('rules', 'qwen3')][string]$Engine = 'rules',
    [string]$Capture = 'docs/telemetry/windows.json'
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true

# The labels are checked after inference. The engine receives only the capture file.
$java = 'java'
if ($env:JAVA_HOME) {
    $binary = $IsWindows ? 'java.exe' : 'java'
    $java = Join-Path $env:JAVA_HOME "bin/$binary"
}
$Engine = $Engine.ToLowerInvariant()
& $java -jar target/triage-lab.jar metrics $Engine $Capture
$report = Get-Content -LiteralPath "target/metrics-$Engine.json" -Raw | ConvertFrom-Json
$hash = (Get-FileHash -LiteralPath $Capture -Algorithm SHA256).Hash.ToLowerInvariant()
$signals = @('NO_SIGNAL', 'CONFIRMATION_FAILURE', 'QUARANTINE', 'NO_SIGNAL', 'DIRECTORY_TIMEOUT', 'CONFLICT')
$expected = @('REVIEW', 'REVIEW', 'DEAD_LETTER', 'REVIEW', 'UPSTREAM_TIMEOUT', 'REVIEW')
$implementation = $Engine -eq 'rules' ? 'rules-v1' : 'qwen3:4b-instruct'
if ($report.inputSha256 -cne $hash -or $report.implementation -cne $implementation -or
    $report.mode -cne 'CAPTURE_REPLAY' -or $report.predictions.Count -ne 6 -or
    $report.engineCalls -ne 2 -or $report.failedCalls -ne 0) {
    throw 'Unexpected telemetry replay metadata.'
}
foreach ($index in 0..5) {
    $entry = $report.predictions[$index]
    $decision = $entry.decision
    $routed = $expected[$index] -cne 'REVIEW'
    if ($entry.window -ne $index + 1 -or $decision.humanReviewRequired -ne $true -or
        $decision.routed -ne $routed -or $decision.runbook -cne $expected[$index] -or
        $decision.signal -cne $signals[$index]) {
        throw "Unexpected triage result at window $($index + 1). Inspect target/metrics-$Engine.json."
    }
    if ($routed) {
        if ($decision.engineRunbook -cne $decision.runbook -or $decision.reason -cne 'SUGGESTED' -or
            $null -eq $entry.assessmentMicros -or $entry.assessmentMicros -lt 0) {
            throw 'Missing routed decision or timing.'
        }
    } elseif ($null -ne $decision.engineRunbook -or $null -ne $entry.assessmentMicros -or
              $decision.reason -cne 'NEEDS_CONTEXT') {
        throw 'The guard should defer without asking an engine.'
    }
    Write-Host "PASS | $($entry.window) | $($decision.signal) | $($decision.runbook) | routed=$routed"
}
Write-Host "PASS | $implementation | 6 windows | 2 engine calls | 4 guarded | human review required"
