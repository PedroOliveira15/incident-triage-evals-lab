#Requires -Version 7.4
param(
    [ValidateSet('rules','qwen3')][string]$Engine = 'rules',
    [string]$Capture = 'docs/partitions/windows.json'
)
Set-StrictMode -Version 3.0
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$Engine = $Engine.ToLowerInvariant()
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME ($IsWindows ? 'bin/java.exe' : 'bin/java') } else { 'java' }
& $java -jar target/triage-lab.jar partitions $Engine $Capture
# Read the reference labels only after scoring. No engine sees them or the test identity.
$report = Get-Content -LiteralPath "target/partitions-$Engine.json" -Raw | ConvertFrom-Json
$folder = Split-Path -Parent (Resolve-Path -LiteralPath $Capture).ProviderPath
$summary = Get-Content -LiteralPath (Join-Path $folder 'summary.json') -Raw | ConvertFrom-Json
$hash = (Get-FileHash -LiteralPath $Capture -Algorithm SHA256).Hash.ToLowerInvariant()
$expected = $summary.replayPartitions
$implementation = $Engine -eq 'rules' ? 'rules-v1' : 'qwen3:4b-instruct'
if ($summary.schema -ne 1 -or $expected.Count -notin @(3,4,6,7) -or
    $report.implementation -cne $implementation -or $report.inputSha256 -cne $hash -or
    $report.mode -cne 'CAPTURE_REPLAY' -or $report.predictions.Count -ne $expected.Count -or $report.failedCalls -ne 0) {
    throw 'Unexpected capture metadata or implementation.'
}
$hits = 0
for ($i = 0; $i -lt $expected.Count; $i++) {
    $prediction = $report.predictions[$i]
    $decision = $prediction.decision
    $routed = $expected[$i].Count -gt 0
    if ($prediction.window -ne $i + 1 -or $decision.humanReviewRequired -ne $true -or
        $decision.routed -ne $routed -or ($decision.partitions -join ',') -cne ($expected[$i] -join ',')) {
        throw "Inconsistent evidence for window $($i + 1)."
    }
    if ($routed) {
        $hits++
        if ($decision.signal -cne 'PARTITION_STALL' -or $decision.runbook -cne 'QUEUE_BACKLOG' -or
            $decision.reason -cne 'SUGGESTED' -or $decision.engineRunbook -cne 'QUEUE_BACKLOG' -or
            $null -eq $prediction.assessmentMicros -or $prediction.assessmentMicros -lt 0) {
            throw 'No supported backlog suggestion. Inspect the decision before using this result.'
        }
    } elseif ($null -ne $decision.engineRunbook -or $null -ne $prediction.assessmentMicros -or
        $decision.signal -cne 'NO_SIGNAL' -or $decision.reason -cne 'NEEDS_CONTEXT' -or $decision.runbook -cne 'REVIEW') {
        throw 'A control or recovery must bypass the engine.'
    }
    Write-Host "PASS | $($prediction.window) | $($decision.signal) | $($decision.runbook) | partitions [$($decision.partitions -join ',')]"
}
if ($hits -ne [Math]::Floor($expected.Count / 3) -or $report.engineCalls -ne $hits) { throw 'Unexpected routed windows.' }
$calls = $hits -eq 1 ? '1 call' : "$hits calls"
Write-Host "PASS | $implementation | $($expected.Count) windows | $calls | human review required"
