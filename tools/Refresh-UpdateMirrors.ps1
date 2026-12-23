# Run after pushing both manifests. Never purge before GitHub has the new content.
param([switch]$VerifyOnly)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
$names = @('stable', 'manifest')
$expected = @{}
function Read-UpdateManifest([string]$Url) {
    $tmp = [IO.Path]::GetTempFileName()
    try {
        Invoke-WebRequest -UseBasicParsing -Uri $Url -TimeoutSec 20 -OutFile $tmp
        Get-Content -LiteralPath $tmp -Encoding UTF8 -Raw | ConvertFrom-Json | ConvertTo-Json -Depth 20 -Compress
    } finally {
        Remove-Item -LiteralPath $tmp -Force
    }
}
foreach ($name in $names) {
    $local = Get-Content -LiteralPath (Join-Path $projectRoot "update/$name.json") -Encoding UTF8 -Raw | ConvertFrom-Json
    $remote = Read-UpdateManifest "https://raw.githubusercontent.com/reziarlleh/YMPlayer2/main/update/$name.json"
    if ($remote -cne ($local | ConvertTo-Json -Depth 20 -Compress)) {
        throw "GitHub $name.json is not the prepared release. Push and verify before refreshing CDN."
    }
    $expected[$name] = $remote
    Write-Output "Verified GitHub Raw $name.json: $($local.versionName)."
}
if (!$VerifyOnly) {
    foreach ($name in $names) {
        $result = Invoke-RestMethod -Uri "https://purge.jsdelivr.net/gh/reziarlleh/YMPlayer2@main/update/$name.json" -TimeoutSec 20
        Write-Output "Requested CDN refresh for $name.json: $($result.status), request $($result.id)."
    }
}
$failed = @()
foreach ($hostName in @('cdn.jsdelivr.net', 'gcore.jsdelivr.net')) {
    foreach ($name in $names) {
        $url = "https://$hostName/gh/reziarlleh/YMPlayer2@main/update/$name.json"
        try {
            $remote = Read-UpdateManifest $url
            $version = ($remote | ConvertFrom-Json).versionName
            if ($remote -cne $expected[$name]) {
                throw "Metadata differ from GitHub Raw (received $version)."
            }
            Write-Output "Verified $hostName $name.json: $version."
        } catch {
            $failed += $url
            Write-Warning "$hostName $name.json verification failed: $($_.Exception.Message)"
        }
    }
}
$checked = @{}
foreach ($name in $names) {
    $apk = ($expected[$name] | ConvertFrom-Json).apk
    $urls = @($apk.primaryUrl, $apk.alternativeUrl)
    if ($apk.alternativeUrl -clike 'https://cdn.jsdelivr.net/*') {
        $urls += $apk.alternativeUrl.Replace('https://cdn.jsdelivr.net/', 'https://gcore.jsdelivr.net/')
    }
    foreach ($url in $urls) {
        if (!$url) { continue }
        $key = "$url $($apk.sizeBytes) $($apk.sha256)"
        if ($checked.ContainsKey($key)) { continue }
        $checked[$key] = $true
        $tmp = [IO.Path]::GetTempFileName()
        try {
            Invoke-WebRequest -UseBasicParsing -Uri $url -TimeoutSec 90 -OutFile $tmp
            if ((Get-Item -LiteralPath $tmp).Length -ne $apk.sizeBytes -or
                (Get-FileHash -LiteralPath $tmp -Algorithm SHA256).Hash -ne $apk.sha256) {
                throw 'APK size or SHA-256 mismatch.'
            }
            Write-Output "Verified APK size and SHA-256 at $url"
        } catch {
            $failed += $url
            Write-Warning "APK verification failed at $url ($($_.Exception.Message))"
        } finally {
            Remove-Item -LiteralPath $tmp -Force
        }
    }
}
if ($failed.Count) {
    throw "Unverified update sources: $($failed -join ', '). Retry with -VerifyOnly."
}
