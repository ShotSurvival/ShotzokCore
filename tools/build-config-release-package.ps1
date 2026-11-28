param(
    [string]$RepositoryRoot = (Split-Path -Parent $PSScriptRoot)
)

$ErrorActionPreference = 'Stop'
$repository = (Resolve-Path -LiteralPath $RepositoryRoot).Path
$configRoot = Join-Path $repository 'production-configs'
$runbook = Join-Path $repository 'docs/CONFIG-RELEASE-DEPLOYMENT.md'
$outputRoot = Join-Path $repository 'build/distributions'
$archive = Join-Path $outputRoot 'shotzokcore-configs.zip'
$configs = @(Get-ChildItem -LiteralPath $configRoot -File -Filter '*.yml' |
        Sort-Object Name)

if ($configs.Count -ne 40) {
    throw "Expected exactly 40 production configs, found $($configs.Count)."
}
if ($configs.Name -contains 'paper-plugin.yml') {
    throw 'paper-plugin.yml is a JAR descriptor and must not enter the owner package.'
}
if (-not (Test-Path -LiteralPath $runbook -PathType Leaf)) {
    throw 'The tracked deployment runbook is missing.'
}

[IO.Directory]::CreateDirectory($outputRoot) | Out-Null
if (Test-Path -LiteralPath $archive) {
    Remove-Item -LiteralPath $archive -Force
}

$manifestLines = foreach ($config in $configs) {
    $hash = (Get-FileHash -LiteralPath $config.FullName -Algorithm SHA256).Hash
    "$hash  configs/$($config.Name)"
}
$manifest = [Text.Encoding]::UTF8.GetBytes(($manifestLines -join "`n") + "`n")
$fixedTime = [DateTimeOffset]::new(2000, 1, 1, 0, 0, 0, [TimeSpan]::Zero)

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$stream = [IO.File]::Open($archive, [IO.FileMode]::CreateNew,
        [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
try {
    $zip = [IO.Compression.ZipArchive]::new(
            $stream, [IO.Compression.ZipArchiveMode]::Create, $true)
    try {
        foreach ($config in $configs) {
            $entry = $zip.CreateEntry(
                    "configs/$($config.Name)",
                    [IO.Compression.CompressionLevel]::Optimal)
            $entry.LastWriteTime = $fixedTime
            $target = $entry.Open()
            try {
                $bytes = [IO.File]::ReadAllBytes($config.FullName)
                $target.Write($bytes, 0, $bytes.Length)
            } finally {
                $target.Dispose()
            }
        }

        $entries = @(
            @{ Name = 'SHA256SUMS.txt'; Bytes = $manifest },
            @{ Name = 'DEPLOYMENT.md'; Bytes = [IO.File]::ReadAllBytes($runbook) }
        )
        foreach ($item in $entries) {
            $entry = $zip.CreateEntry(
                    $item.Name,
                    [IO.Compression.CompressionLevel]::Optimal)
            $entry.LastWriteTime = $fixedTime
            $target = $entry.Open()
            try {
                $target.Write($item.Bytes, 0, $item.Bytes.Length)
            } finally {
                $target.Dispose()
            }
        }
    } finally {
        $zip.Dispose()
    }
} finally {
    $stream.Dispose()
}

$archiveInfo = Get-Item -LiteralPath $archive
$archiveHash = (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash
[PSCustomObject]@{
    Path = $archiveInfo.FullName
    Entries = 42
    Bytes = $archiveInfo.Length
    Sha256 = $archiveHash
}
