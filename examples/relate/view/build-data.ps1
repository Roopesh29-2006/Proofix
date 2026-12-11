# Asks Relate the queries in queries\ and writes data.json and data.js for index.html.
# Each query's rows are copied exactly as Relate returned them. Needs relate on the PATH.
# Usage: powershell -ExecutionPolicy Bypass -File examples\relate\view\build-data.ps1 [output folder]
param([string]$Out = $PSScriptRoot)
$ErrorActionPreference = 'Stop'
$utf8 = New-Object System.Text.UTF8Encoding $false
[Console]::OutputEncoding = $utf8
$OutputEncoding = $utf8
$store = Join-Path $PSScriptRoot '..\quickcart.rl'
$parts = @()
foreach ($file in Get-ChildItem (Join-Path $PSScriptRoot 'queries') -Filter *.cypher | Sort-Object Name) {
    $cypher = [IO.File]::ReadAllText($file.FullName, $utf8).Replace("`r", '').TrimEnd("`n")
    # --max-rows 0: without it Relate returns only the first 100 rows.
    $answer = ($cypher | relate query --json --read-only --max-rows 0 -d $store) -join ''
    if ($LASTEXITCODE -ne 0) { throw "relate failed for $($file.Name)" }
    $start = '{"data":'
    $end = $answer.LastIndexOf(',"timings":')
    if (-not $answer.StartsWith($start + '[') -or $end -lt 0) { throw "unexpected answer from relate for $($file.Name)" }
    $rows = $answer.Substring($start.Length, $end - $start.Length)
    $text = $cypher.Replace('\', '\\').Replace('"', '\"').Replace("`n", '\n')
    $parts += "`n`"$($file.BaseName)`":{`"cypher`":`"$text`",`"rows`":$rows}"
}
$json = '{' + ($parts -join ',') + "`n}"
$Out = (Resolve-Path $Out).Path
[IO.File]::WriteAllText((Join-Path $Out 'data.json'), "$json`n", $utf8)
[IO.File]::WriteAllText((Join-Path $Out 'data.js'), "window.GRAPH_VIEW_DATA =`n$json;`n", $utf8)
Write-Output 'wrote data.json and data.js'
