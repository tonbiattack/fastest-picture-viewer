#!/usr/bin/env pwsh
<#
.SYNOPSIS
    画像読み込み計測のシナリオを実機で流し、結果を集計する (Issue #187)。

.DESCRIPTION
    計測用ビルド（debug + -Pfpv.applicationIdSuffix=.perf）を入れた端末で、
    シナリオを再生し、logcat・gfxinfo・meminfo を集めて
    scripts/perf/aggregate.py でレポートを作る。

    端末の設定（アニメーション倍率・画面消灯時間）を変更するため、
    計測後は `-Command restore` で戻すこと。

.EXAMPLE
    # 端末側の準備（アニメーション無効化・画面消灯を延ばす・アプリ起動）
    .\scripts\perf\run.ps1 -Command prepare -Serial 6ad7aa65

    # コールドキャッシュでグリッド高速スクロールを計測
    .\scripts\perf\run.ps1 -Command run -Serial 6ad7aa65 -Scenario grid_fast_scroll -ColdCache -Label grid_fast_cold

    # ウォームキャッシュで同じシナリオ
    .\scripts\perf\run.ps1 -Command run -Serial 6ad7aa65 -Scenario grid_fast_scroll -Label grid_fast_warm

    # 複数回まとめて集計
    .\scripts\perf\run.ps1 -Command report -OutDir captures\perf\187

    # 端末設定を戻す
    .\scripts\perf\run.ps1 -Command restore -Serial 6ad7aa65
#>
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('prepare', 'run', 'report', 'restore')]
    [string]$Command,

    [string]$Serial = '',

    [string]$Scenario = 'grid_fast_scroll',

    # 計測用ビルドのパッケージ（debug に applicationIdSuffix=.perf を付けたもの）
    [string]$Package = 'com.tonbiattack.fastestpictureviewer.perf',

    [string]$Activity = 'com.tonbiattack.fastestpictureviewer.MainActivity',

    [string]$OutDir = 'captures\perf\187',

    # 結果ディレクトリ名。空なら Scenario + 時刻
    [string]$Label = '',

    # メモリ/ディスクキャッシュを消してから計測する
    [switch]$ColdCache,

    [int]$Repeat = 1,

    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$action = 'com.tonbiattack.fastestpictureviewer.perf.CONTROL'
$python = 'python'

function Resolve-Serial {
    param([string]$Value)
    if ($Value) { return $Value }
    $devices = (& adb devices) | Select-String -Pattern '^\S+\s+device$' | ForEach-Object { ($_ -split '\s+')[0] }
    if ($devices.Count -ne 1) {
        throw "端末を1台に絞れません（$($devices.Count) 台）。-Serial で指定してください: $($devices -join ', ')"
    }
    return $devices[0]
}

function Invoke-Adb {
    param([string[]]$Arguments, [switch]$Quiet)
    if ($DryRun) {
        Write-Host "adb -s $script:targetSerial $($Arguments -join ' ')"
        return ''
    }
    $output = & adb -s $script:targetSerial @Arguments 2>&1
    if (-not $Quiet -and $output) { $output | ForEach-Object { Write-Host "  $_" } }
    return ($output -join "`n")
}

function Send-Control {
    param([string]$Command, [string]$ScenarioName = '')
    $adbArgs = @(
        'shell', 'am', 'broadcast', '-a', $action,
        '--es', 'command', $Command
    )
    if ($ScenarioName) { $adbArgs += @('--es', 'scenario', $ScenarioName) }
    # 計測用アプリだけが受け取るよう、対象パッケージを明示する
    $adbArgs += @('-p', $Package)
    return (Invoke-Adb -Arguments $adbArgs -Quiet)
}

function Assert-Installed {
    $listed = Invoke-Adb -Arguments @('shell', 'pm', 'list', 'packages', $Package) -Quiet
    if ($listed -notmatch [regex]::Escape($Package)) {
        throw "計測用ビルド ($Package) が入っていません。debug APK を -Pfpv.applicationIdSuffix=.perf でビルドして入れてください。"
    }
}

$script:targetSerial = Resolve-Serial -Value $Serial
Write-Host "device: $script:targetSerial"

switch ($Command) {
    'prepare' {
        Assert-Installed
        Write-Host 'アニメーションを無効化し、画面消灯を延ばします'
        Invoke-Adb -Arguments @('shell', 'settings', 'put', 'global', 'window_animation_scale', '0') -Quiet
        Invoke-Adb -Arguments @('shell', 'settings', 'put', 'global', 'transition_animation_scale', '0') -Quiet
        Invoke-Adb -Arguments @('shell', 'settings', 'put', 'global', 'animator_duration_scale', '0') -Quiet
        Invoke-Adb -Arguments @('shell', 'settings', 'put', 'system', 'screen_off_timeout', '1800000') -Quiet
        Invoke-Adb -Arguments @('shell', 'input', 'keyevent', 'KEYCODE_WAKEUP') -Quiet
        Invoke-Adb -Arguments @('shell', 'wm', 'dismiss-keyguard') -Quiet
        Invoke-Adb -Arguments @('shell', 'am', 'force-stop', $Package) -Quiet
        Invoke-Adb -Arguments @('shell', 'am', 'start', '-n', "$Package/$Activity") -Quiet
        Start-Sleep -Seconds 3
        Write-Host '準備完了（フォルダ一覧が出ていることを確認してください）'
    }
    'restore' {
        Write-Host 'アニメーションと画面消灯時間を戻します'
        Invoke-Adb -Arguments @('shell', 'settings', 'put', 'global', 'window_animation_scale', '1') -Quiet
        Invoke-Adb -Arguments @('shell', 'settings', 'put', 'global', 'transition_animation_scale', '1') -Quiet
        Invoke-Adb -Arguments @('shell', 'settings', 'put', 'global', 'animator_duration_scale', '1') -Quiet
        Invoke-Adb -Arguments @('shell', 'settings', 'put', 'system', 'screen_off_timeout', '60000') -Quiet
        Write-Host '戻しました（端末の他の設定は変更していません）'
    }
    'run' {
        Assert-Installed
        if (-not $Label) {
            $Label = "$Scenario`_$(Get-Date -Format 'yyyyMMdd-HHmmss')"
        }
        $runDir = Join-Path $OutDir $Label
        New-Item -ItemType Directory -Path $runDir -Force | Out-Null
        Write-Host "run dir: $runDir"

        if ($ColdCache) {
            Write-Host 'キャッシュを消去します'
            Send-Control -Command 'clear_cache' | Out-Null
            Start-Sleep -Seconds 2
        }

        Write-Host 'logcat を消去し、gfxinfo をリセットします'
        Invoke-Adb -Arguments @('logcat', '-c') -Quiet
        Invoke-Adb -Arguments @('shell', 'dumpsys', 'gfxinfo', $Package, 'reset') -Quiet

        Write-Host "シナリオ $Scenario を開始します (repeat=$Repeat)"
        Send-Control -Command 'begin' -ScenarioName $Scenario | Out-Null
        & $python (Join-Path $PSScriptRoot 'scenario.py') --scenario $Scenario --serial $script:targetSerial --execute --repeat $Repeat
        if ($LASTEXITCODE -ne 0) { throw "scenario.py が失敗しました (exit $LASTEXITCODE)" }
        Send-Control -Command 'end' | Out-Null
        Send-Control -Command 'dump' | Out-Null
        Start-Sleep -Seconds 1

        Write-Host 'logcat / gfxinfo / meminfo を集めます'
        $logcat = Invoke-Adb -Arguments @('logcat', '-d', '-s', 'FPV-Image:I') -Quiet
        Set-Content -Path (Join-Path $runDir 'logcat.txt') -Value $logcat -Encoding UTF8
        $gfx = Invoke-Adb -Arguments @('shell', 'dumpsys', 'gfxinfo', $Package) -Quiet
        Set-Content -Path (Join-Path $runDir 'gfxinfo.txt') -Value $gfx -Encoding UTF8
        $mem = Invoke-Adb -Arguments @('shell', 'dumpsys', 'meminfo', $Package) -Quiet
        Set-Content -Path (Join-Path $runDir 'meminfo.txt') -Value $mem -Encoding UTF8

        # 次の計測に備えて集計をリセットする（アプリは起動したまま）
        Send-Control -Command 'reset' | Out-Null

        & $python (Join-Path $PSScriptRoot 'aggregate.py') --run-dir $runDir `
            --out (Join-Path $runDir 'report.md') `
            --json (Join-Path $runDir 'result.json') `
            --csv (Join-Path $runDir 'result.csv') --cross-check
        Write-Host "完了: $(Join-Path $runDir 'report.md')"
    }
    'report' {
        $dirs = Get-ChildItem -Path $OutDir -Directory | Sort-Object Name
        if (-not $dirs) { throw "$OutDir に計測結果がありません" }
        $aggregateArgs = @()
        foreach ($dir in $dirs) { $aggregateArgs += @('--run-dir', $dir.FullName) }
        $aggregateArgs += @('--out', (Join-Path $OutDir 'report.md'),
                   '--json', (Join-Path $OutDir 'result.json'),
                   '--csv', (Join-Path $OutDir 'result.csv'), '--cross-check')
        & $python (Join-Path $PSScriptRoot 'aggregate.py') @aggregateArgs
        if ($LASTEXITCODE -ne 0) { throw "aggregate.py が失敗しました (exit $LASTEXITCODE)" }
        Write-Host "完了: $(Join-Path $OutDir 'report.md')"
    }
}

