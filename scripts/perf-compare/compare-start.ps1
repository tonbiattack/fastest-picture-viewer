<#
.SYNOPSIS
    ギャラリーアプリのコールド起動・ウォーム起動の時間を比較計測する。

.DESCRIPTION
    対象アプリをラウンドロビンで 1 つずつ計測する。同じラウンドの中で全アプリを
    測るため、時間帯による端末の状態変化が比較に効きにくい。

    コールド起動: am force-stop -> 4 秒待機 -> am start -W の TotalTime
    ウォーム起動: HOME に戻す -> 3 秒待機 -> am start -W の TotalTime

.PARAMETER Serial
    adb のシリアル（例: 100.125.7.3:5555）

.PARAMETER Rounds
    各アプリを何回測るか（既定 5）

.PARAMETER OutDir
    CSV の出力先（既定はスクリプトと同じフォルダ配下の out）

.PARAMETER Apps
    計測するアプリ名の配列。省略時は全アプリ（例: -Apps Pictobi,Google-photos）

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts\perf-compare\compare-start.ps1 -Serial 100.125.7.3:5555 -Rounds 5
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$Serial,

    [int]$Rounds = 5,

    [string]$OutDir = '',

    [string[]]$Apps = @('Pictobi', 'Google-photos', 'OPPO-photos')
)

$ErrorActionPreference = 'Stop'

# 比較対象。Act は `am start -n` に渡す Activity 名。
$registry = @(
    @{ Name = 'Pictobi';       Pkg = 'com.tonbiattack.fastestpictureviewer'; Act = 'com.tonbiattack.fastestpictureviewer/.MainActivity' },
    @{ Name = 'Google-photos'; Pkg = 'com.google.android.apps.photos';         Act = 'com.google.android.apps.photos/.home.HomeActivity' },
    @{ Name = 'OPPO-photos';   Pkg = 'com.coloros.gallery3d';                Act = 'com.coloros.gallery3d/.app.MainActivity' }
)

$targets = @($registry | Where-Object { $Apps -contains $_.Name })
if ($targets.Count -eq 0) {
    throw "計測対象がありません。指定できる名前: $($registry.Name -join ', ')"
}

# $PSScriptRoot は param の既定値では使えない環境があるため、ここで決める
if ([string]::IsNullOrWhiteSpace($OutDir)) {
    $OutDir = Join-Path $env:TEMP 'perf-compare'
}

New-Item -ItemType Directory -Path $OutDir -Force | Out-Null

function Invoke-Adb {
    param([string[]]$AdbArgs)
    # $Args は PowerShell の自動変数なので引数名に使わない
    return (& adb -s $Serial @AdbArgs 2>&1 | Out-String)
}

function Get-TotalTime {
    param([string]$Text)
    if ($Text -match 'TotalTime:\s*(\d+)') { return [int]$Matches[1] }
    return -1
}

Write-Output "serial=$Serial rounds=$Rounds apps=$($targets.Name -join ', ')"

$results = @()

foreach ($round in 1..$Rounds) {
    foreach ($app in $targets) {
        # コールド起動
        Invoke-Adb @('shell', "am force-stop $($app.Pkg)") | Out-Null
        Start-Sleep -Seconds 4
        $cold = Invoke-Adb @('shell', "am start -W -n $($app.Act)")
        $coldMs = Get-TotalTime $cold
        Start-Sleep -Seconds 3

        # ウォーム起動（ホームに戻してから再表示）
        Invoke-Adb @('shell', 'input keyevent KEYCODE_HOME') | Out-Null
        Start-Sleep -Seconds 3
        $warm = Invoke-Adb @('shell', "am start -W -n $($app.Act)")
        $warmMs = Get-TotalTime $warm
        Invoke-Adb @('shell', 'input keyevent KEYCODE_HOME') | Out-Null
        Start-Sleep -Seconds 1

        $results += [pscustomobject]@{
            Round = $round
            App   = $app.Name
            Cold  = $coldMs
            Warm  = $warmMs
        }
        Write-Output ("round {0} {1,-13} cold={2,6} ms  warm={3,6} ms" -f $round, $app.Name, $coldMs, $warmMs)
    }
}

$csv = Join-Path $OutDir 'startup.csv'
$results | Export-Csv -Path $csv -NoTypeInformation -Encoding utf8

Write-Output ''
Write-Output '=== 中央値 (ms) ==='
foreach ($app in $targets) {
    $rows = @($results | Where-Object { $_.App -eq $app.Name })
    $coldSorted = @($rows.Cold | Sort-Object)
    $warmSorted = @($rows.Warm | Sort-Object)
    $coldMed = if ($coldSorted.Count % 2 -eq 1) {
        $coldSorted[[int][math]::Floor($coldSorted.Count / 2)]
    } else {
        [int](($coldSorted[$coldSorted.Count / 2 - 1] + $coldSorted[$coldSorted.Count / 2]) / 2)
    }
    $warmMed = if ($warmSorted.Count % 2 -eq 1) {
        $warmSorted[[int][math]::Floor($warmSorted.Count / 2)]
    } else {
        [int](($warmSorted[$warmSorted.Count / 2 - 1] + $warmSorted[$warmSorted.Count / 2]) / 2)
    }
    Write-Output ("{0,-13} cold median={1,6} (min {2,5} / max {3,5})  warm median={4,6}" -f `
        $app.Name, $coldMed, $coldSorted[0], $coldSorted[-1], $warmMed)
}

Write-Output ''
Write-Output "CSV: $csv"
