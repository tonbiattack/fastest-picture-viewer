# 起動・復帰・フォルダ遷移の性能ベンチマーク (Issue #99)
#
# 使い方:
#   powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1
#   powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1 -Scenario cold
#   powershell -ExecutionPolicy Bypass -File scripts\benchmark.ps1 -Runs 20 -Baseline captures\perf\baseline.json
#
# 前提:
#   - 端末が USB デバッグで接続され、Pictobi がインストール済み
#   - 画像の閲覧権限を許可済みで、初回スキャンが完了している
#   - 計測用に -Pfpv.perfTrace=true でビルドした APK を入れておく（debug は既定で有効）
#
# 安全:
#   - force-stop とタップ操作のみ。写真・アプリデータは削除しない
#   - 端末側に作る一時ファイルはスクリーンショットのみで、取得後に削除する
#
# 出力:
#   captures\perf\<timestamp>.json   … 生の試行値と集計
#   captures\perf\<timestamp>.csv    … 1 行 1 試行（表計算で見る用）

[CmdletBinding()]
param(
    [ValidateSet('cold', 'warm', 'navigation', 'scroll', 'search', 'all')]
    [string]$Scenario = 'all',

    [int]$Runs = 10,

    # スクロール計測で 1 試行あたりに流すスワイプ回数 (Issue #112)
    [int]$ScrollSwipes = 8,

    [string]$Serial,

    [string]$Package = 'com.tonbiattack.fastestpictureviewer',
    [string]$Activity = '.MainActivity',

    # 比較対象の前回結果（JSON）。指定すると回帰の有無を表示する
    [string]$Baseline,

    # 計測した APK で無効化した機能名（記録用）。-Pfpv.disable と同じ文字列を渡す
    [string]$DisabledFeatures,

    # 起動時間の目標（ミリ秒）。P50 がこれを下回れば達成
    [long]$TargetMs = 1000,

    [string]$OutputDir = 'captures\perf'
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot

function Get-SdkDirFromLocalProperties {
    $localProperties = Join-Path $projectRoot 'local.properties'
    if (-not (Test-Path $localProperties)) { return $null }
    $line = Get-Content $localProperties |
        Where-Object { $_ -match '^\s*sdk\.dir\s*=' } |
        Select-Object -First 1
    if (-not $line) { return $null }
    $value = ($line -split '=', 2)[1].Trim()
    return $value -replace '\\\\', '\' -replace '\\:', ':' -replace '\\=', '='
}

function Resolve-Adb {
    $onPath = Get-Command adb -ErrorAction SilentlyContinue
    if ($onPath) { return $onPath.Source }
    $sdk = $env:ANDROID_HOME
    if (-not $sdk) { $sdk = $env:ANDROID_SDK_ROOT }
    if (-not $sdk) { $sdk = Get-SdkDirFromLocalProperties }
    if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
    $candidate = Join-Path $sdk 'platform-tools\adb.exe'
    if (Test-Path $candidate) { return $candidate }
    throw 'adb が見つかりません。scripts\setup-android-env.ps1 か PATH 設定を確認してください。'
}

$script:Adb = Resolve-Adb

function Invoke-AdbText {
    param([string[]]$AdbArgs)
    # adb は正常時も stderr に警告を出す（例: Activity not started, its current task
    # has been brought to the front）。ErrorActionPreference=Stop のままだと
    # そこで止まるため、この呼び出しだけ Continue にする
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $out = & $script:Adb @AdbArgs 2>&1
    } finally {
        $ErrorActionPreference = $previous
    }
    return ($out -join "`n")
}

function Resolve-Target {
    $lines = & $script:Adb devices
    $serials = @()
    foreach ($line in $lines) {
        if ($line -match '^(\S+)\t(device)$') { $serials += $Matches[1] }
    }
    if ($Serial) {
        if ($serials -notcontains $Serial) { throw "指定した端末が device 状態ではありません: $Serial" }
        return $Serial
    }
    if ($serials.Count -eq 1) { return $serials[0] }
    if ($serials.Count -eq 0) { throw 'ADB に接続された端末がありません。' }
    throw ("端末が複数あります。-Serial で指定してください: {0}" -f ($serials -join ', '))
}

function Get-DeviceInfo {
    param([string]$Target)
    $model = (Invoke-AdbText @('-s', $Target, 'shell', 'getprop', 'ro.product.model')).Trim()
    $sdk = (Invoke-AdbText @('-s', $Target, 'shell', 'getprop', 'ro.build.version.sdk')).Trim()
    $release = (Invoke-AdbText @('-s', $Target, 'shell', 'getprop', 'ro.build.version.release')).Trim()
    $versionName = ''
    $dump = Invoke-AdbText @('-s', $Target, 'shell', 'dumpsys', 'package', $Package)
    $m = [regex]::Match($dump, 'versionName=(\S+)')
    if ($m.Success) { $versionName = $m.Groups[1].Value }
    return [pscustomobject]@{
        model     = $model
        android   = $release
        sdk       = $sdk
        appVersion = $versionName
        serial    = $Target
    }
}

# 画像件数（条件の記録用）
function Get-ImageCount {
    param([string]$Target)
    $text = Invoke-AdbText @('-s', $Target, 'shell',
        'content query --uri content://media/external/images/media --projection _id | wc -l')
    $value = ($text -replace '[^\d]', '')
    if ($value) { return [int]$value }
    return $null
}

# logcat の FPV-Startup から、指定スパンの値を取り出す
function Get-SpanValue {
    param([string]$LogText, [string]$SpanName)
    $m = [regex]::Match($LogText, "span=$([regex]::Escape($SpanName)) ms=(\d+)")
    if ($m.Success) { return [long]$m.Groups[1].Value }
    return $null
}

function Clear-Logcat {
    param([string]$Target)
    Invoke-AdbText @('-s', $Target, 'logcat', '-c') | Out-Null
}

function Get-StartupLog {
    param([string]$Target)
    # タグで絞ると取得が速い。起動直後のログだけを見る
    return Invoke-AdbText @('-s', $Target, 'logcat', '-d', '-s', 'FPV-Startup:I')
}

function Stop-App {
    param([string]$Target)
    Invoke-AdbText @('-s', $Target, 'shell', 'am', 'force-stop', $Package) | Out-Null
}

# ビルド時に無効化した機能名をアプリの起動ログから読む (Issue #112)。
# apk の BuildConfig は端末側から読めないため、起動時に 1 行だけ出している
function Get-ReportedDisabledFeatures {
    param([string]$Target)
    Stop-App -Target $Target
    Start-Sleep -Milliseconds 300
    Clear-Logcat -Target $Target
    Invoke-AdbText @('-s', $Target, 'shell', 'am', 'start', '-n', "$Package/$Activity") | Out-Null
    $value = $null
    $deadline = (Get-Date).AddMilliseconds(6000)
    while ((Get-Date) -lt $deadline) {
        $log = Get-StartupLog -Target $Target
        $m = [regex]::Match($log, 'perf_disabled=(\S*)')
        if ($m.Success) { $value = $m.Groups[1].Value; break }
        Start-Sleep -Milliseconds 100
    }
    Stop-App -Target $Target
    Start-Sleep -Milliseconds 300
    return $value
}

# アニメーションを止めて揺らぎを減らす。計測後に元へ戻す
function Disable-Animations {
    param([string]$Target)
    $keys = @('window_animation_scale', 'transition_animation_scale', 'animator_duration_scale')
    $script:AnimationBackup = @{}
    foreach ($key in $keys) {
        $current = (Invoke-AdbText @('-s', $Target, 'shell', 'settings', 'get', 'global', $key)).Trim()
        $script:AnimationBackup[$key] = $current
        Invoke-AdbText @('-s', $Target, 'shell', 'settings', 'put', 'global', $key, '0') | Out-Null
    }
}

function Restore-Animations {
    param([string]$Target)
    if (-not $script:AnimationBackup) { return }
    foreach ($key in $script:AnimationBackup.Keys) {
        $value = $script:AnimationBackup[$key]
        if ($value -and $value -ne 'null') {
            Invoke-AdbText @('-s', $Target, 'shell', 'settings', 'put', 'global', $key, $value) | Out-Null
        } else {
            Invoke-AdbText @('-s', $Target, 'shell', 'settings', 'delete', 'global', $key) | Out-Null
        }
    }
}

# 画面に一覧が出ているか（初回フレームの判定に使う補助）
function Wait-ForFolders {
    param([string]$Target, [int]$TimeoutMs = 15000)
    $deadline = (Get-Date).AddMilliseconds($TimeoutMs)
    while ((Get-Date) -lt $deadline) {
        $text = Invoke-AdbText @('-s', $Target, 'logcat', '-d', '-s', 'FPV-Startup:I')
        if ($text -match 'mark=folder_list_drawn') { return $true }
        Start-Sleep -Milliseconds 100
    }
    return $false
}

function Measure-ColdStart {
    param([string]$Target)
    $values = @()
    for ($i = 1; $i -le $Runs; $i++) {
        Stop-App -Target $Target
        Start-Sleep -Milliseconds 800
        Clear-Logcat -Target $Target

        # am start -W は Activity の起動完了を待つ（描画開始まで）
        $startText = Invoke-AdbText @('-s', $Target, 'shell', 'am', 'start', '-W', '-n', "$Package/$Activity")
        $amTotal = $null
        $m = [regex]::Match($startText, 'TotalTime:\s*(\d+)')
        if ($m.Success) { $amTotal = [long]$m.Groups[1].Value }

        # アプリ側の区間計測（初回フレーム）を待つ
        Wait-ForFolders -Target $Target | Out-Null
        $log = Get-StartupLog -Target $Target
        $drawn = Get-SpanValue -LogText $log -SpanName 'app_oncreate_start>folder_list_drawn'
        $dbOpen = Get-SpanValue -LogText $log -SpanName 'app_oncreate_start>db_open'

        # 「一覧が出た時点」を主指標にする。取れなければ am の値で代替
        $primary = if ($drawn -ne $null) { $drawn } else { $amTotal }
        $values += [pscustomobject]@{
            run        = $i
            totalMs    = $amTotal
            firstFrameMs = $drawn
            dbOpenMs   = $dbOpen
            valueMs    = $primary
            source     = $(if ($drawn -ne $null) { 'app_trace' } else { 'am_total' })
        }
        Write-Host ("  cold run {0}: firstFrame={1}ms am={2}ms" -f $i, $drawn, $amTotal)
        Stop-App -Target $Target
        Start-Sleep -Milliseconds 300
    }
    return $values
}

function Measure-WarmResume {
    param([string]$Target)
    $values = @()
    # 起動したまま、ホームへ戻って復帰する時間を測る
    Stop-App -Target $Target
    Start-Sleep -Milliseconds 500
    Invoke-AdbText @('-s', $Target, 'shell', 'am', 'start', '-n', "$Package/$Activity") | Out-Null
    Start-Sleep -Seconds 3

    for ($i = 1; $i -le $Runs; $i++) {
        Invoke-AdbText @('-s', $Target, 'shell', 'input', 'keyevent', 'KEYCODE_HOME') | Out-Null
        Start-Sleep -Milliseconds 700
        Clear-Logcat -Target $Target
        Invoke-AdbText @('-s', $Target, 'shell', 'am', 'start', '-n', "$Package/$Activity") | Out-Null
        # 復帰時の区間ログ（resume_start → folder_list_resumed）を待つ
        $duration = $null
        $deadline = (Get-Date).AddMilliseconds(8000)
        while ((Get-Date) -lt $deadline) {
            $log = Get-StartupLog -Target $Target
            $duration = Get-SpanValue -LogText $log -SpanName 'resume_start>folder_list_resumed'
            if ($duration -ne $null) { break }
            Start-Sleep -Milliseconds 100
        }
        $values += [pscustomobject]@{
            run     = $i
            valueMs = $duration
            source  = 'app_trace'
        }
        Write-Host ("  warm run {0}: {1}ms" -f $i, $duration)
        Start-Sleep -Milliseconds 300
    }
    return $values
}

# フォルダを開いてグリッドが描画されるまで、戻って一覧が出るまで。
# 開く側はアプリ内の計測（Issue #112 で追加した grid_open → grid_first_frame）を使う。
# アプリ側のトレースが無い場合は絶対時間ではなく「測れなかった」として扱う
function Measure-Navigation {
    param([string]$Target)

    $values = @()
    Stop-App -Target $Target
    Start-Sleep -Milliseconds 500
    Invoke-AdbText @('-s', $Target, 'shell', 'am', 'start', '-n', "$Package/$Activity") | Out-Null
    Start-Sleep -Seconds 3

    $dim = Get-ScreenSize -Target $Target
    $tapX = [int]($dim.Width / 4)
    $tapY = [int]($dim.Height / 3)

    for ($i = 1; $i -le $Runs; $i++) {
        # グリッドに居るままなら一覧へ戻す
        $doc = Get-UiXml -Target $Target
        if (-not (Find-UiCenter -Document $doc -Pattern 'フォルダを検索')) {
            Invoke-AdbText @('-s', $Target, 'shell', 'input', 'keyevent', 'KEYCODE_BACK') | Out-Null
            Start-Sleep -Milliseconds 900
        }

        Clear-Logcat -Target $Target
        Invoke-AdbText @('-s', $Target, 'shell', 'input', 'tap', "$tapX", "$tapY") | Out-Null

        $openMs = $null
        $imagesMs = $null
        $deadline = (Get-Date).AddMilliseconds(6000)
        while ((Get-Date) -lt $deadline) {
            $log = Get-StartupLog -Target $Target
            if (-not $openMs) {
                $openMs = Get-SpanValue -LogText $log -SpanName 'grid_open>grid_first_frame'
            }
            if (-not $imagesMs) {
                $imagesMs = Get-SpanValue -LogText $log -SpanName 'grid_open>grid_images_ready'
            }
            if (($null -ne $openMs) -and ($null -ne $imagesMs)) { break }
            Start-Sleep -Milliseconds 50
        }

        # 戻る（グリッド→一覧）。UI ダンプで一覧の検索ボタンが出るまでを測る
        $sw2 = [System.Diagnostics.Stopwatch]::StartNew()
        Invoke-AdbText @('-s', $Target, 'shell', 'input', 'keyevent', 'KEYCODE_BACK') | Out-Null
        $backMs = $null
        $backDeadline = (Get-Date).AddMilliseconds(5000)
        while ((Get-Date) -lt $backDeadline) {
            $doc2 = Get-UiXml -Target $Target
            if (Find-UiCenter -Document $doc2 -Pattern 'フォルダを検索') { break }
            Start-Sleep -Milliseconds 80
        }
        $sw2.Stop()
        if ($null -eq $openMs) { $backMs = $null } else { $backMs = $sw2.ElapsedMilliseconds }

        $values += [pscustomobject]@{
            run       = $i
            firstFrameMs = $openMs
            imagesMs  = $imagesMs
            backMs    = $backMs
            backSource = 'ui_dump_poll'
            valueMs   = $openMs
            source    = 'app_trace_grid_open'
        }
        Write-Host ("  nav run {0}: firstFrame={1}ms images={2}ms back={3}ms" -f $i, $openMs, $imagesMs, $backMs)
        Start-Sleep -Milliseconds 300
    }
    return $values
}

# --- Issue #112: スクロール・検索・メモリの計測 ---

# 画面サイズ (px)
function Get-ScreenSize {
    param([string]$Target)
    $size = (Invoke-AdbText @('-s', $Target, 'shell', 'wm', 'size')) -join ' '
    $m = [regex]::Match($size, '(\d+)x(\d+)')
    if (-not $m.Success) { throw '画面サイズを取得できませんでした' }
    return [pscustomobject]@{ Width = [int]$m.Groups[1].Value; Height = [int]$m.Groups[2].Value }
}

# UI ツリーを取得する（要素の座標を画面サイズから推測しないため）
function Get-UiXml {
    param([string]$Target)
    $remote = '/sdcard/fpv-bench-ui.xml'
    $local = Join-Path $env:TEMP 'fpv-bench-ui.xml'
    Invoke-AdbText @('-s', $Target, 'shell', 'uiautomator', 'dump', $remote) | Out-Null
    Invoke-AdbText @('-s', $Target, 'pull', $remote, $local) | Out-Null
    Invoke-AdbText @('-s', $Target, 'shell', 'rm', '-f', $remote) | Out-Null
    return [xml](Get-Content -Path $local -Encoding UTF8 -Raw)
}

# text / content-desc が [Pattern] に一致する最初の要素の中心座標を返す
function Find-UiCenter {
    param($Document, [string]$Pattern)
    foreach ($node in $Document.SelectNodes('//node')) {
        $label = "{0} {1}" -f $node.text, $node.'content-desc'
        if ($label -notmatch $Pattern) { continue }
        $m = [regex]::Match([string]$node.bounds, '\[(\d+),(\d+)\]\[(\d+),(\d+)\]')
        if (-not $m.Success) { continue }
        $x1 = [int]$m.Groups[1].Value; $y1 = [int]$m.Groups[2].Value
        $x2 = [int]$m.Groups[3].Value; $y2 = [int]$m.Groups[4].Value
        if ($x2 -le $x1 -or $y2 -le $y1) { continue }
        return [pscustomobject]@{ X = [int](($x1 + $x2) / 2); Y = [int](($y1 + $y2) / 2) }
    }
    return $null
}

# 描画統計をリセットする（gfxinfo は直近の描画だけを見るため）
function Reset-FrameStats {
    param([string]$Target)
    Invoke-AdbText @('-s', $Target, 'shell', 'dumpsys', 'gfxinfo', $Package, 'reset') | Out-Null
}

# 描画統計からフレーム時間のパーセンタイルとジャンク率を取る
function Get-FrameStats {
    param([string]$Target)
    $text = Invoke-AdbText @('-s', $Target, 'shell', 'dumpsys', 'gfxinfo', $Package)
    $p50 = $null; $p90 = $null; $p95 = $null; $janky = $null
    foreach ($percentile in @(50, 90, 95)) {
        $pattern = ('(?:{0}th percentile|P{0}):\s*(\d+)ms' -f $percentile)
        $m = [regex]::Match($text, $pattern)
        $value = if ($m.Success) { [long]$m.Groups[1].Value } else { $null }
        if ($percentile -eq 50) { $p50 = $value }
        if ($percentile -eq 90) { $p90 = $value }
        if ($percentile -eq 95) { $p95 = $value }
    }
    $j = [regex]::Match($text, 'Janky frames:\s*\d+\s*\(([\d.]+)%\)')
    if ($j.Success) { $janky = [double]$j.Groups[1].Value }
    return [pscustomobject]@{ p50 = $p50; p90 = $p90; p95 = $p95; jankyPct = $janky }
}

# アプリのメモリ使用量 (TOTAL PSS, KB)。GC や再構築の影響を疑うときの材料 (Issue #112)
function Get-TotalPssKb {
    param([string]$Target)
    $text = Invoke-AdbText @('-s', $Target, 'shell', 'dumpsys', 'meminfo', $Package)
    $m = [regex]::Match($text, 'TOTAL PSS:\s*(\d+)')
    if (-not $m.Success) { $m = [regex]::Match($text, 'TOTAL\s+(\d+)') }
    if ($m.Success) { return [long]$m.Groups[1].Value }
    return $null
}

# 一覧またはグリッドを一定量スクロールし、フレーム時間を測る
function Measure-Scroll {
    param([string]$Target, [switch]$InFolder)

    $values = @()
    $dim = Get-ScreenSize -Target $Target
    $midX = [int]($dim.Width / 2)
    $fromY = [int]($dim.Height * 0.75)
    $toY = [int]($dim.Height * 0.30)
    $swipes = $ScrollSwipes

    Stop-App -Target $Target
    Start-Sleep -Milliseconds 500
    Invoke-AdbText @('-s', $Target, 'shell', 'am', 'start', '-n', "$Package/$Activity") | Out-Null
    Start-Sleep -Seconds 3

    for ($i = 1; $i -le $Runs; $i++) {
        if ($InFolder) {
            # 一覧の先頭付近のセルを開く（フォルダの中身をスクロールする）
            $cellX = [int]($dim.Width / 4)
            $cellY = [int]($dim.Height / 3)
            Invoke-AdbText @('-s', $Target, 'shell', 'input', 'tap', "$cellX", "$cellY") | Out-Null
            Start-Sleep -Milliseconds 1500
        } else {
            # 毎回同じ位置から測るため、先頭まで戻す
            for ($k = 0; $k -lt ($swipes + 2); $k++) {
                Invoke-AdbText @('-s', $Target, 'shell', 'input', 'swipe',
                    "$midX", "$toY", "$midX", "$fromY", '120') | Out-Null
            }
            Start-Sleep -Milliseconds 600
        }

        Reset-FrameStats -Target $Target
        for ($k = 0; $k -lt $swipes; $k++) {
            Invoke-AdbText @('-s', $Target, 'shell', 'input', 'swipe',
                "$midX", "$fromY", "$midX", "$toY", '180') | Out-Null
        }
        Start-Sleep -Milliseconds 900

        $stats = Get-FrameStats -Target $Target
        $pss = Get-TotalPssKb -Target $Target
        $values += [pscustomobject]@{
            run       = $i
            valueMs   = $stats.p95
            p50FrameMs = $stats.p50
            p90FrameMs = $stats.p90
            p95FrameMs = $stats.p95
            jankyPct  = $stats.jankyPct
            pssKb     = $pss
            source    = 'gfxinfo_p95'
        }
        Write-Host ("  scroll run {0}: p95={1}ms janky={2}% pss={3}KB" -f `
            $i, $stats.p95, $stats.jankyPct, $pss)

        if ($InFolder) {
            Invoke-AdbText @('-s', $Target, 'shell', 'input', 'keyevent', 'KEYCODE_BACK') | Out-Null
            Start-Sleep -Milliseconds 800
        }
    }
    return $values
}

# 検索バーに入力してから絞り込み結果が出るまでを測る (Issue #112)
function Measure-Search {
    param([string]$Target, [string]$QueryText = 'a')

    # 検索はフォルダ一覧が表示されている状態から始める
    Stop-App -Target $Target
    Start-Sleep -Milliseconds 500
    Invoke-AdbText @('-s', $Target, 'shell', 'am', 'start', '-n', "$Package/$Activity") | Out-Null
    Start-Sleep -Seconds 3

    $values = @()
    for ($i = 1; $i -le $Runs; $i++) {
        $doc = Get-UiXml -Target $Target
        $open = Find-UiCenter -Document $doc -Pattern 'フォルダを検索'
        if (-not $open) {
            $values += [pscustomobject]@{
                run = $i; valueMs = $null; chars = 0; pssKb = $null; source = 'search_bar_not_found'
            }
            Write-Host ("  search run {0}: 検索バーを開けませんでした" -f $i)
            continue
        }
        Invoke-AdbText @('-s', $Target, 'shell', 'input', 'tap', "$($open.X)", "$($open.Y)") | Out-Null
        Start-Sleep -Milliseconds 700

        Clear-Logcat -Target $Target
        Invoke-AdbText @('-s', $Target, 'shell', 'input', 'text', $QueryText) | Out-Null

        $duration = $null
        $deadline = (Get-Date).AddMilliseconds(4000)
        while ((Get-Date) -lt $deadline) {
            $log = Get-StartupLog -Target $Target
            $duration = Get-SpanValue -LogText $log -SpanName 'search_input>search_ready'
            if ($duration -ne $null) { break }
            Start-Sleep -Milliseconds 60
        }
        $pss = Get-TotalPssKb -Target $Target
        $values += [pscustomobject]@{
            run     = $i
            valueMs = $duration
            chars   = $QueryText.Length
            pssKb   = $pss
            source  = 'app_trace'
        }
        Write-Host ("  search run {0}: {1}ms" -f $i, $duration)

        # 後片付け: 入力を消して検索モードを終了する
        for ($k = 0; $k -lt 4; $k++) {
            Invoke-AdbText @('-s', $Target, 'shell', 'input', 'keyevent', 'KEYCODE_DEL') | Out-Null
        }
        Start-Sleep -Milliseconds 300
        $doc2 = Get-UiXml -Target $Target
        $close = Find-UiCenter -Document $doc2 -Pattern '検索を閉じる'
        if ($close) {
            Invoke-AdbText @('-s', $Target, 'shell', 'input', 'tap', "$($close.X)", "$($close.Y)") | Out-Null
            Start-Sleep -Milliseconds 600
        }
    }
    Stop-App -Target $Target
    return $values
}

# --- 集計（アプリ側の BenchmarkStatsTest と同じ定義） ---
function Get-Percentile {
    param([long[]]$Sorted, [double]$Percentile)
    if (-not $Sorted -or $Sorted.Count -eq 0) { return $null }
    if ($Sorted.Count -eq 1) { return $Sorted[0] }
    $position = [Math]::Ceiling($Percentile / 100.0 * $Sorted.Count)
    $index = [Math]::Max(0, [Math]::Min($Sorted.Count - 1, $position - 1))
    return $Sorted[$index]
}

function Get-Summary {
    param([object[]]$Rows, [string]$Name)
    $valid = @($Rows | Where-Object { $_.valueMs -ne $null } | ForEach-Object { [long]$_.valueMs } | Sort-Object)
    if ($valid.Count -eq 0) {
        return [pscustomobject]@{
            scenario = $Name; runs = $Rows.Count; validRuns = 0
            failedRuns = $Rows.Count; min = $null; max = $null; p50 = $null; p95 = $null
        }
    }
    return [pscustomobject]@{
        scenario   = $Name
        runs       = $Rows.Count
        validRuns  = $valid.Count
        failedRuns = $Rows.Count - $valid.Count
        min        = $valid[0]
        max        = $valid[$valid.Count - 1]
        p50        = Get-Percentile -Sorted $valid -Percentile 50
        p95        = Get-Percentile -Sorted $valid -Percentile 95
    }
}

# --- 実行 ---
$target = Resolve-Target
$device = Get-DeviceInfo -Target $target
$imageCount = Get-ImageCount -Target $target

# 計測したビルドの条件をアプリのログから取得する（-DisabledFeatures 指定が無いとき）
if (-not $PSBoundParameters.ContainsKey('DisabledFeatures')) {
    $disabledFromLog = Get-ReportedDisabledFeatures -Target $target
    if ($disabledFromLog -ne $null) { $DisabledFeatures = $disabledFromLog }
}

Write-Host '=== 計測条件 ===' -ForegroundColor Cyan
Write-Host ("端末: {0} (Android {1} / API {2})" -f $device.model, $device.android, $device.sdk)
Write-Host ("アプリ: {0}" -f $device.appVersion)
Write-Host ("画像: {0}" -f $(if ($imageCount) { "$imageCount 件" } else { '取得できません' }))
Write-Host ("試行: {0} 回 / シナリオ: {1}" -f $Runs, $Scenario)
Write-Host ("目標: 初回フレーム P50 < {0}ms" -f $TargetMs)

# どの機能を切って測ったかを記録する (Issue #112)。buildConfigField の値は
# apk 内の BuildConfig クラスに埋まっているため、端末側からは読めない。
# 呼び出し側がスクリプト引数で渡した場合のみ記録する
Write-Host ("無効化した機能: {0}" -f $(if ($DisabledFeatures) { $DisabledFeatures } else { 'なし（すべて有効）' }))
Write-Host ''

Disable-Animations -Target $target
$results = [ordered]@{}
$rawRows = @()

try {
    if ($Scenario -in @('cold', 'all')) {
        Write-Host '--- コールド起動 ---' -ForegroundColor Yellow
        $rows = Measure-ColdStart -Target $target
        $results['cold_start'] = Get-Summary -Rows $rows -Name 'cold_start'
        $rawRows += $rows | ForEach-Object { $_ | Add-Member -NotePropertyName scenario -NotePropertyValue 'cold_start' -PassThru }
    }
    if ($Scenario -in @('warm', 'all')) {
        Write-Host '--- 復帰（ウォーム） ---' -ForegroundColor Yellow
        $rows = Measure-WarmResume -Target $target
        $results['warm_resume'] = Get-Summary -Rows $rows -Name 'warm_resume'
        $rawRows += $rows | ForEach-Object { $_ | Add-Member -NotePropertyName scenario -NotePropertyValue 'warm_resume' -PassThru }
    }
    if ($Scenario -in @('navigation', 'all')) {
        Write-Host '--- フォルダ遷移 ---' -ForegroundColor Yellow
        $rows = Measure-Navigation -Target $target
        $results['navigation'] = Get-Summary -Rows $rows -Name 'navigation'
        $rawRows += $rows | ForEach-Object { $_ | Add-Member -NotePropertyName scenario -NotePropertyValue 'navigation' -PassThru }
    }
    if ($Scenario -in @('scroll')) {
        Write-Host '--- 一覧スクロール (フレーム時間) ---' -ForegroundColor Yellow
        $rows = Measure-Scroll -Target $target
        $results['scroll_list'] = Get-Summary -Rows $rows -Name 'scroll_list'
        $rawRows += $rows | ForEach-Object { $_ | Add-Member -NotePropertyName scenario -NotePropertyValue 'scroll_list' -PassThru }

        Write-Host '--- グリッドスクロール (フレーム時間) ---' -ForegroundColor Yellow
        $rows = Measure-Scroll -Target $target -InFolder
        $results['scroll_grid'] = Get-Summary -Rows $rows -Name 'scroll_grid'
        $rawRows += $rows | ForEach-Object { $_ | Add-Member -NotePropertyName scenario -NotePropertyValue 'scroll_grid' -PassThru }
    }
    if ($Scenario -in @('search')) {
        Write-Host '--- 検索入力 → 結果 ---' -ForegroundColor Yellow
        $rows = Measure-Search -Target $target
        $results['search'] = Get-Summary -Rows $rows -Name 'search'
        $rawRows += $rows | ForEach-Object { $_ | Add-Member -NotePropertyName scenario -NotePropertyValue 'search' -PassThru }
    }
}
finally {
    Restore-Animations -Target $target
}

# --- 出力 ---
$dir = [System.IO.Path]::GetFullPath((Join-Path $projectRoot $OutputDir))
if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$jsonPath = Join-Path $dir "$stamp.json"
$csvPath = Join-Path $dir "$stamp.csv"

$report = [ordered]@{
    generatedAt = (Get-Date).ToString('o')
    device      = $device
    imageCount  = $imageCount
    runs        = $Runs
    unit        = 'ms'
    targetMs    = $TargetMs
    disabledFeatures = $DisabledFeatures
    scenarios   = $results
}

# ベースラインとの比較
if ($Baseline) {
    $baselinePath = [System.IO.Path]::GetFullPath((Join-Path $projectRoot $Baseline))
    if (Test-Path $baselinePath) {
        $base = Get-Content $baselinePath -Raw -Encoding UTF8 | ConvertFrom-Json
        $comparison = [ordered]@{}
        foreach ($key in $results.Keys) {
            $currentP50 = $results[$key].p50
            $baseP50 = $null
            if ($base.scenarios -and $base.scenarios.$key) { $baseP50 = $base.scenarios.$key.p50 }
            if ($currentP50 -ne $null -and $baseP50 -ne $null -and $baseP50 -gt 0) {
                $ratio = [double]$currentP50 / [double]$baseP50
                $comparison[$key] = [ordered]@{
                    baselineP50 = $baseP50
                    currentP50  = $currentP50
                    deltaMs     = [long]$currentP50 - [long]$baseP50
                    ratio       = [Math]::Round($ratio, 3)
                    regressed   = ($ratio -ge 1.05)
                    improved    = ($ratio -le (1 / 1.05))
                }
            }
        }
        $report['comparison'] = $comparison
    } else {
        Write-Host ("ベースラインが見つかりません: {0}" -f $baselinePath) -ForegroundColor Yellow
    }
}

$report | ConvertTo-Json -Depth 8 | Set-Content -Path $jsonPath -Encoding UTF8
$rawRows | Export-Csv -Path $csvPath -NoTypeInformation -Encoding UTF8

Write-Host ''
Write-Host '=== 結果 ===' -ForegroundColor Cyan
foreach ($key in $results.Keys) {
    $s = $results[$key]
    $line = "{0}: P50={1}ms P95={2}ms min={3} max={4} (n={5}/{6})" -f `
        $s.scenario, $s.p50, $s.p95, $s.min, $s.max, $s.validRuns, $s.runs
    Write-Host $line
}

if ($results.Contains('cold_start')) {
    $p50 = $results['cold_start'].p50
    if ($p50 -ne $null) {
        if ($p50 -lt $TargetMs) {
            Write-Host ("目標達成: P50 {0}ms < {1}ms" -f $p50, $TargetMs) -ForegroundColor Green
        } else {
            Write-Host ("目標未達: P50 {0}ms >= {1}ms" -f $p50, $TargetMs) -ForegroundColor Yellow
        }
    }
}

if ($report['comparison']) {
    Write-Host ''
    Write-Host '=== ベースライン比較 ===' -ForegroundColor Cyan
    foreach ($key in $report['comparison'].Keys) {
        $c = $report['comparison'][$key]
        $mark = if ($c.regressed) { '回帰' } elseif ($c.improved) { '改善' } else { '変化なし' }
        Write-Host ("{0}: {1} ({2}ms → {3}ms, {4})" -f $key, $mark, $c.baselineP50, $c.currentP50, $c.ratio)
    }
}

Write-Host ''
Write-Host ("保存: {0}" -f $jsonPath) -ForegroundColor Green
Write-Host ("保存: {0}" -f $csvPath) -ForegroundColor Green
