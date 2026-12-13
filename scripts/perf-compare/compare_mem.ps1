<#
.SYNOPSIS
    ギャラリーアプリのメモリ使用量（PSS）を比較計測する。

.DESCRIPTION
    同じ手順で「起動 -> 10 秒待機 -> 2 回スワイプ -> dumpsys meminfo」を全アプリに繰り返し、
    TOTAL PSS / TOTAL RSS を表示する。アプリごとに起動直後の状態を揃えるため、
    1 アプリを測るたびに force-stop している。

.PARAMETER Serial
    adb のシリアル

.PARAMETER Rounds
    各アプリを何回測るか（既定 2）

.PARAMETER Apps
    計測するアプリ名の配列（既定は全アプリ）

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\perf-compare\compare_mem.ps1 -Serial 100.125.7.3:5555
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$Serial,

    [int]$Rounds = 2,

    [string[]]$Apps = @('Pictobi', 'Google-photos', 'OPPO-photos')
)

$ErrorActionPreference = 'Stop'

$registry = @(
    @{ Name = 'Pictobi';       Pkg = 'com.tonbiattack.fastestpictureviewer'; Act = 'com.tonbiattack.fastestpictureviewer/.MainActivity' },
    @{ Name = 'Google-photos'; Pkg = 'com.google.android.apps.photos';         Act = 'com.google.android.apps.photos/.home.HomeActivity' },
    @{ Name = 'OPPO-photos';   Pkg = 'com.coloros.gallery3d';                Act = 'com.coloros.gallery3d/.app.MainActivity' }
)

$targets = @($registry | Where-Object { $Apps -contains $_.Name })
if ($targets.Count -eq 0) {
    throw "計測対象がありません。指定できる名前: $($registry.Name -join ', ')"
}

function Invoke-Adb {
    param([string[]]$AdbArgs)
    return (& adb -s $Serial @AdbArgs 2>&1 | Out-String)
}

$results = @()

foreach ($round in 1..$Rounds) {
    foreach ($app in $targets) {
        Invoke-Adb @('shell', "am force-stop $($app.Pkg)") | Out-Null
        Start-Sleep -Seconds 3
        Invoke-Adb @('shell', "am start -n $($app.Act)") | Out-Null
        Start-Sleep -Seconds 10
        # 一覧にサムネイルを載せた状態で測る
        for ($i = 0; $i -lt 2; $i++) {
            Invoke-Adb @('shell', 'input swipe 540 1900 540 700 140') | Out-Null
            Start-Sleep -Milliseconds 600
        }
        Start-Sleep -Seconds 2

        $procId = (Invoke-Adb @('shell', "pidof $($app.Pkg)")).Trim()
        if ([string]::IsNullOrWhiteSpace($procId)) {
            Write-Output ("run{0} {1,-14} pid を取得できませんでした" -f $round, $app.Name)
            continue
        }
        $mem = Invoke-Adb @('shell', "dumpsys meminfo $procId")
        $pss = if ($mem -match 'TOTAL PSS:\s*(\d+)') { [int]$Matches[1] } else { -1 }
        $rss = if ($mem -match 'TOTAL RSS:\s*(\d+)') { [int]$Matches[1] } else { -1 }

        $results += [pscustomobject]@{ Round = $round; App = $app.Name; Pid = $procId; PssKb = $pss; RssKb = $rss }
        Write-Output ("run{0} {1,-14} PSS={2,7} KB  RSS={3,7} KB" -f $round, $app.Name, $pss, $rss)
    }
}

Write-Output ''
Write-Output '=== 中央値 (MB) ==='
foreach ($app in $targets) {
    $rows = @($results | Where-Object { $_.App -eq $app.Name -and $_.PssKb -gt 0 })
    if ($rows.Count -eq 0) { continue }
    $pssSorted = @($rows.PssKb | Sort-Object)
    $mid = [int][math]::Floor($pssSorted.Count / 2)
    Write-Output ("{0,-14} PSS median={1,7:N0} KB ({2:N0} MB)  min {3:N0} / max {4:N0} KB" -f `
        $app.Name, $pssSorted[$mid], ($pssSorted[$mid] / 1024), $pssSorted[0], $pssSorted[-1])
}
