# X1 kill switch host: compiles guard.cs, then reads commands from X1, one per
# line ("SET|...", "OFF", "STATE", "QUIT"). Since 0.1.2 the filters are static
# WFP objects: they stay when X1 closes stdin, dies or this script ends (no
# leak after a crash), and go away with "OFF" or a Windows restart.
param([string]$Source)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
try {
    Add-Type -TypeDefinition ([IO.File]::ReadAllText($Source)) -Language CSharp
    $g = New-Object X1.Guard
} catch {
    [Console]::Out.WriteLine('ERR ' + ($_.Exception.Message -replace "`r?`n", ' '))
    [Console]::Out.Flush()
    exit 1
}
[Console]::Out.WriteLine('READY')
[Console]::Out.Flush()
while ($true) {
    $line = [Console]::In.ReadLine()
    if ($line -eq $null -or $line -eq 'QUIT') { break }
    try {
        $r = $g.Command($line)
        [Console]::Out.WriteLine($r)
    } catch {
        $m = $_.Exception.Message
        if ($_.Exception.InnerException) { $m = $_.Exception.InnerException.Message }
        [Console]::Out.WriteLine('ERR ' + ($m -replace "`r?`n", ' '))
    }
    [Console]::Out.Flush()
}
$g.Dispose()
