# Read process counters only for the three specific R64 test participants.
param([switch]$Monitor)
$ErrorActionPreference = 'Stop'
$root = Join-Path $env:LOCALAPPDATA 'BDP\metrics64'
$first = (Get-Content -LiteralPath "$root\window.json" -Raw | ConvertFrom-Json).first
if ($first -ne 1798635600) { throw 'Unexpected observation window' }
$targets = @{36448='java'; 29904='python'; 25088='mysqld'}
$birth = @{}
foreach ($key in $targets.Keys) {
    $item = Get-Process -Id $key
    if ($item.ProcessName -ne $targets[$key]) { throw 'Participant mismatch' }
    $birth[$key] = $item.StartTime.ToUniversalTime().Ticks
}
function Get-BdpResourceReading([int]$Sequence) {
    $items = foreach ($key in $targets.Keys) {
        $item = Get-Process -Id $key -ErrorAction SilentlyContinue
        if (!$item -or $item.StartTime.ToUniversalTime().Ticks -ne $birth[$key]) {
            @{id=$key; absent=$true}
        } else {
            @{id=$key; cpuSeconds=[math]::Round($item.CPU,3); workingSet=$item.WorkingSet64
              privateBytes=$item.PrivateMemorySize64; threads=$item.Threads.Count; handles=$item.HandleCount}
        }
    }
    @{seq=$Sequence; epoch=[DateTimeOffset]::UtcNow.ToUnixTimeSeconds(); items=$items} | ConvertTo-Json -Compress -Depth 4
}
if (!$Monitor) { Get-BdpResourceReading -1; return }
if ([DateTimeOffset]::UtcNow.ToUnixTimeSeconds() -gt $first) { throw 'Late start' }
$out = [IO.File]::Open("$root\resources.jsonl", [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::Read)
$writer = [IO.StreamWriter]::new($out)
try {
    for ($index = 0; $index -le 240; $index++) {
        $delay = ($first + $index*60)*1000 - [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
        if ($delay -gt 0) { Start-Sleep -Milliseconds $delay }
        if ([DateTimeOffset]::UtcNow.ToUnixTimeSeconds() -gt $first+14415) { break }
        $writer.WriteLine((Get-BdpResourceReading $index))
        $writer.Flush()
    }
} finally {
    $writer.Dispose()
    $out.Dispose()
}
