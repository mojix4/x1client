# X1 kill switch host: compiles guard.cs, then holds its WFP session while it
# reads commands from X1, one per line ("SET|...", "OFF", "QUIT"). The filters
# belong to this process: they go away when X1 closes stdin (or dies) and this
# script ends.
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
