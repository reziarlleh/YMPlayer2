# Run after pushing both manifests. Never purge before GitHub has the new content.
param(
    [switch]$VerifyOnly,
    [ValidateSet('cdn/stable', 'cdn/manifest', 'gcore/stable', 'gcore/manifest')]
    [string]$RetryFeed,
    [switch]$WaitForCache
)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
if ($WaitForCache -and !$RetryFeed) { throw 'Use -WaitForCache with a single -RetryFeed.' }
$names = @('stable', 'manifest')
$mirrors = @('cdn', 'gcore')
if ($RetryFeed) {
    $mirror, $feed = $RetryFeed.Split('/')
    $names = @($feed)
    $mirrors = @($mirror)
}
$expected = @{}
function Read-UpdateManifest([string]$Url) {
    $response = Invoke-WebRequest -UseBasicParsing -Uri $Url -TimeoutSec 20
    $data = [Text.Encoding]::UTF8.GetString($response.RawContentStream.ToArray()).TrimStart([char]0xfeff) | ConvertFrom-Json
    $age = $response.Headers['Age'] -join ''
    $delay = 0
    if ($age -match '^\d+$' -and ($response.Headers['Cache-Control'] -join ',') -match '\bs-maxage\s*=\s*(\d+)') {
        $delay = [long]$Matches[1] - [long]$age
    }
    [pscustomobject]@{ Data = $data; Json = ($data | ConvertTo-Json -Depth 20 -Compress); Delay = $delay }
}
foreach ($name in $names) {
    $local = Get-Content -LiteralPath (Join-Path $projectRoot "update/$name.json") -Encoding UTF8 -Raw | ConvertFrom-Json
    $expected[$name] = $local | ConvertTo-Json -Depth 20 -Compress
    if ($RetryFeed) { continue }
    $remote = Read-UpdateManifest "https://raw.githubusercontent.com/reziarlleh/YMPlayer2/main/update/$name.json"
    if ($remote.Json -cne $expected[$name]) {
        throw "GitHub $name.json is not the prepared release. Push and verify before refreshing CDN."
    }
    Write-Output "Verified GitHub Raw $name.json: $($local.versionName)."
}
if (!$VerifyOnly -and !$RetryFeed) {
    foreach ($name in $names) {
        $result = Invoke-RestMethod -Uri "https://purge.jsdelivr.net/gh/reziarlleh/YMPlayer2@main/update/$name.json" -TimeoutSec 20
        $path = $result.paths."/gh/reziarlleh/YMPlayer2@main/update/$name.json"
        Write-Output "Purge request $($result.id) for $name.json: $($result.status), throttled=$($path.throttled), providers=$($path.providers | ConvertTo-Json -Compress)."
    }
}
$failed = @()
$pending = @()
foreach ($mirror in $mirrors) {
    $hostName = "$mirror.jsdelivr.net"
    foreach ($name in $names) {
        $url = "https://$hostName/gh/reziarlleh/YMPlayer2@main/update/$name.json"
        try {
            $remote = Read-UpdateManifest $url
            $target = $expected[$name] | ConvertFrom-Json
            # A successful purge does not guarantee that another hostname is fresh.
            # Retry only the exact URL, once. Never add a cache-busting query.
            if ($remote.Delay -gt 0 -and $remote.Delay -le 86400 -and
                $remote.Data.packageName -ceq $target.packageName -and $remote.Data.channel -ceq $target.channel -and
                $remote.Data.versionCode -gt 0 -and $remote.Data.versionCode -lt $target.versionCode -and
                $remote.Data.versionName -cmatch ('-build' + $remote.Data.versionCode + '$')) {
                $wait = $remote.Delay + 5
                $when = (Get-Date).AddSeconds($wait).ToString('yyyy-MM-dd HH:mm:ss zzz')
                Write-Output "Pending cache: $url serves $($remote.Data.versionName), expected $($target.versionName). Estimated recheck $when."
                if (!$WaitForCache) {
                    $pending += "$mirror/$name"
                    continue
                }
                Start-Sleep -Seconds $wait
                $remote = Read-UpdateManifest $url
            }
            $version = $remote.Data.versionName
            if ($remote.Json -cne $expected[$name]) {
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
    if ($RetryFeed) { break }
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
foreach ($feed in $pending) {
    Write-Output "Retry just this feed: pwsh -File tools/Refresh-UpdateMirrors.ps1 -RetryFeed $feed -WaitForCache"
}
if ($failed.Count) {
    throw "Unverified update sources: $($failed -join ', '). Retry with -VerifyOnly."
}
if ($pending.Count) { exit 2 }
