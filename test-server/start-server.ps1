# Local ShotzokCore test server (Purpur 1.21.11).
# Requires Java 25 for current ExcellentEconomy.
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
$javaCandidates = @(
    "C:\Program Files\Java\jdk-25\bin\java.exe",
    "C:\Program Files\Eclipse Adoptium\jdk-25.0.1.8-hotspot\bin\java.exe"
)
$java = $javaCandidates | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
if (-not $java) { $java = "java" }
& $java -Xms1G -Xmx2G -jar purpur-1.21.11-2568.jar --nogui
