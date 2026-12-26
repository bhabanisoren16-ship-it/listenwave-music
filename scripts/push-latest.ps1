param(
    [string]$Message = ""
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
function Write-Utf8NoBom([string]$Path, [string]$Text) {
    [System.IO.File]::WriteAllText($Path, $Text, $utf8NoBom)
}

Push-Location $root

try {
    $gradlePath = Join-Path $root "app\build.gradle.kts"
    $gradle = [System.IO.File]::ReadAllText($gradlePath)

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
    Write-Utf8NoBom $gradlePath $gradle

    $prevTag = (git tag --list 'v*' --sort=-v:refname | Select-Object -First 1)
    $range = if ($prevTag) { "$prevTag..HEAD" } else { "HEAD~5..HEAD" }
    $notes = (git log $range --no-merges --format="- %s" | Where-Object { $_ -and $_ -notmatch '^- (Auto-bump|Bump version|Release v)' } | Select-Object -First 8)
    if (-not $notes) {
        $notes = @("- Latest app improvements and fixes.")
    }

    $fastlanePath = Join-Path $root "fastlane\metadata\android\en-US\changelogs\$nextCode.txt"
    $docsPath = Join-Path $root "docs\releases\$nextVer.md"
    Write-Utf8NoBom $fastlanePath (($notes -join "`n") + "`n")
    Write-Utf8NoBom $docsPath ((@("**What's new in Wave v$nextVer**") + $notes -join "`n") + "`n")

    foreach ($rel in @("site\index.html", "site\privacy\index.html", "site\assets\home.js")) {
        $p = Join-Path $root $rel
        if (Test-Path $p) {
            $content = [System.IO.File]::ReadAllText($p)
            $content = $content -replace [regex]::Escape("v$curVer"), "v$nextVer"
            Write-Utf8NoBom $p $content
        }
    }
    $iosSource = Join-Path $root "site\ios\source.json"
    if (Test-Path $iosSource) {
        $content = [System.IO.File]::ReadAllText($iosSource)
        $content = $content -replace "`"version`": `"$curVer`"", "`"version`": `"$nextVer`""
        $content = $content -replace [regex]::Escape("(v$curVer)"), "(v$nextVer)"
        Write-Utf8NoBom $iosSource $content
    }

    $commitMsg = if ($Message) { "$Message (v$nextVer)" } else { "Release latest changes (v$nextVer)" }
    git add -A
    git commit -m $commitMsg
    git pull --rebase --autostash origin main
    git push origin main
    Write-Host "Pushed v$nextVer ($nextCode) to origin/main."
} finally {
    Pop-Location
}
