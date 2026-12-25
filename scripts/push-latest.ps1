param(
    [string]$Message = ""
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root

try {
    $gradlePath = Join-Path $root "app\build.gradle.kts"
    $gradle = Get-Content $gradlePath -Raw

    if ($gradle -notmatch 'versionCode\s*=\s*(\d+)' -or $gradle -notmatch 'versionName\s*=\s*"([^"]+)"') {
        throw "Could not parse versionCode / versionName in app/build.gradle.kts"
    }

    $curCode = [int]([regex]::Match($gradle, 'versionCode\s*=\s*(\d+)').Groups[1].Value)
    $curVer = ([regex]::Match($gradle, 'versionName\s*=\s*"([^"]+)"').Groups[1].Value)

    $parts = $curVer.Split('.')
    $nextPatch = [int]($parts[2] -replace '-.*$', '') + 1
    $nextVer = "$($parts[0]).$($parts[1]).$nextPatch"
    $nextCode = $curCode + 1

    $gradle = $gradle -replace "versionCode = $curCode", "versionCode = $nextCode"
    $gradle = $gradle -replace "versionName = `"$curVer`"", "versionName = `"$nextVer`""
    Set-Content $gradlePath $gradle -NoNewline -Encoding UTF8

    $prevTag = (git tag --list 'v*' --sort=-v:refname | Select-Object -First 1)
    $range = if ($prevTag) { "$prevTag..HEAD" } else { "HEAD~5..HEAD" }
    $notes = (git log $range --no-merges --format="- %s" | Where-Object { $_ -and $_ -notmatch '^- (Auto-bump|Bump version|Release v)' } | Select-Object -First 8)
    if (-not $notes) {
        $notes = @("- Latest app improvements and fixes.")
    }

    $fastlanePath = Join-Path $root "fastlane\metadata\android\en-US\changelogs\$nextCode.txt"
    $docsPath = Join-Path $root "docs\releases\$nextVer.md"
    Set-Content $fastlanePath ($notes -join "`n") -Encoding UTF8
    Set-Content $docsPath (@("**What's new in Wave v$nextVer**") + $notes -join "`n") -Encoding UTF8

    foreach ($rel in @("site\index.html", "site\privacy\index.html", "site\assets\home.js")) {
        $p = Join-Path $root $rel
        if (Test-Path $p) {
            (Get-Content $p -Raw) -replace [regex]::Escape("v$curVer"), "v$nextVer" | Set-Content $p -NoNewline -Encoding UTF8
        }
    }
    $iosSource = Join-Path $root "site\ios\source.json"
    if (Test-Path $iosSource) {
        (Get-Content $iosSource -Raw) -replace "`"version`": `"$curVer`"", "`"version`": `"$nextVer`"" | Set-Content $iosSource -NoNewline -Encoding UTF8
    }

    $commitMsg = if ($Message) { "$Message (v$nextVer)" } else { "Release latest changes (v$nextVer)" }
    git add -A
    git commit -m $commitMsg
    git push origin main
    Write-Host "Pushed v$nextVer ($nextCode) to origin/main."
} finally {
    Pop-Location
}
