# 本地 Java 类型检查（应急层）：JDK17 + 本机 android.jar + androidx 桩类型。
# 日常检查已改用 check\gradlecheck.cmd（Gradle 分层验收）—— 那条路线覆盖更全
# （真依赖、真 R 按 XML 生成、SDK 35、警告可见）且更快。本脚本只在 Gradle 起不来时兜底，
# 注意它抓不到资源/manifest/真依赖差异，R 桩也不看 XML。
# 用法：powershell -NoProfile -ExecutionPolicy Bypass -File check\javacheck.ps1
$ErrorActionPreference = 'Continue'
# JDK17：先认写死的路径（另一台开发机），再扫常见安装位置自动兜底
$javacCandidates = @(
    'C:\Users\EDY\.jdks\corretto-17.0.20.1\bin\javac.exe',
    "$env:USERPROFILE\.jdks\corretto-17*\bin\javac.exe",
    'C:\Program Files\Java\jdk-17*\bin\javac.exe',
    'C:\Program Files\Eclipse Adoptium\jdk-17*\bin\javac.exe'
)
$javac = $null
foreach ($candidate in $javacCandidates) {
    $resolved = Resolve-Path $candidate -ErrorAction SilentlyContinue
    if ($resolved) {
        $javac = $resolved[0].Path
        break
    }
}
$androidJar = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platforms\android-35\android.jar'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$src = Join-Path $root '..\app\src\main\java'
$wallSrc = Join-Path $src 'io\github\sdnasdas\wallswitch'
$stubs = Join-Path $root 'stubs'
$work = Join-Path $root 'work'
New-Item -ItemType Directory -Force (Join-Path $work 'stubs\io\github\sdnasdas\wallswitch') | Out-Null

if (-not (Test-Path $javac)) {
    Write-Host "未找到 javac: $javac" -ForegroundColor Red
    exit 1
}
if (-not (Test-Path $androidJar)) {
    Write-Host "未找到 android.jar: $androidJar" -ForegroundColor Red
    exit 1
}

# 1) 从源码收集 R.* 引用，生成 R 桩（真实 R 由构建工具生成，本地用桩代替）
$types = 'id', 'string', 'layout', 'style', 'drawable', 'array', 'color', 'dimen', 'bool'
$sb = New-Object System.Text.StringBuilder
[void]$sb.AppendLine('package io.github.sdnasdas.wallswitch;')
[void]$sb.AppendLine('public final class R {')
$counter = 0
# R.* 引用只可能来自我们自己的包，扫描时限定 io\github\sdnasdas\wallswitch 子目录
$wallFiles = @(Get-ChildItem $wallSrc -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
foreach ($type in $types) {
    $names = Select-String -Path $wallFiles -Pattern "\bR\.$type\.(\w+)" -AllMatches |
        ForEach-Object { $_.Matches } |
        ForEach-Object { $_.Groups[1].Value } |
        Sort-Object -Unique
    if (-not $names) { continue }
    [void]$sb.AppendLine("  public static final class $type {")
    foreach ($name in $names) {
        $counter++
        [void]$sb.AppendLine("    public static final int $name = $counter;")
    }
    [void]$sb.AppendLine('  }')
}
[void]$sb.AppendLine('}')
Set-Content -Path (Join-Path $work 'stubs\io\github\sdnasdas\wallswitch\R.java') -Value $sb.ToString() -Encoding ASCII

# 2) javac 类型检查（sourcepath 挂上桩目录，androidx 引用由桩解析）
#    用参数数组传递，避免 PowerShell 5.1 对 native 参数的解析问题
#    递归收集整个 app/src/main/java（含 vendor 进来的 glwallpaper 子包）
$files = @(Get-ChildItem $src -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
$javacArgs = @(
    '-J-Duser.language=en',
    '-J-Duser.country=US',
    '-proc:none',
    '-encoding', 'UTF-8',
    '-d', (Join-Path $work 'out'),
    '-cp', $androidJar,
    '-sourcepath', "$src;$(Join-Path $work 'stubs');$stubs"
) + $files
& $javac $javacArgs
if ($LASTEXITCODE -eq 0) {
    Write-Host '== Java type check PASSED =='
    exit 0
} else {
    Write-Host '== Java type check FAILED =='
    exit 1
}