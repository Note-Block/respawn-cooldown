param(
    [Parameter(Mandatory = $true)]
    [string]$PaperApiJar,

    [string]$LibsDir = "",

    [string[]]$ExtraLibs = @(),

    [string]$JdkHome = ""
)

$ErrorActionPreference = "Stop"
$root = $PSScriptRoot
$pluginName = "RespawnCooldown"

$javac = $null
$jarTool = $null
if ($JdkHome) {
    $javac = Join-Path $JdkHome "bin\javac.exe"
    $jarTool = Join-Path $JdkHome "bin\jar.exe"
    if (-not (Test-Path -LiteralPath $javac)) { throw "找不到 javac: $javac" }
    if (-not (Test-Path -LiteralPath $jarTool)) { throw "找不到 jar: $jarTool" }
} else {
    $javacCmd = Get-Command javac.exe -ErrorAction SilentlyContinue
    $jarCmd = Get-Command jar.exe -ErrorAction SilentlyContinue
    if (-not $javacCmd -or -not $jarCmd) {
        throw "未找到 JDK。请安装 JDK 21，或使用 -JdkHome 指定 JDK 根目录。"
    }
    $javac = $javacCmd.Source
    $jarTool = $jarCmd.Source
}

$versionOutput = (& $javac -version 2>&1 | Out-String)
if ($versionOutput -notmatch "javac\s+(\d+)") {
    throw "无法识别 javac 版本: $versionOutput"
}
if ([int]$Matches[1] -lt 21) {
    throw "需要 JDK 21 或更高版本；当前: $versionOutput"
}

if (-not (Test-Path -LiteralPath $PaperApiJar)) {
    throw "找不到 Paper API jar: $PaperApiJar"
}
$paper = (Resolve-Path -LiteralPath $PaperApiJar).Path

$classpath = @($paper)
if ($LibsDir) {
    if (-not (Test-Path -LiteralPath $LibsDir)) {
        throw "找不到 LibsDir: $LibsDir"
    }
    $resolvedLibs = (Resolve-Path -LiteralPath $LibsDir).Path
    $classpath += @(Get-ChildItem -LiteralPath $resolvedLibs -File -Filter *.jar | ForEach-Object FullName)
}
foreach ($extra in $ExtraLibs) {
    if (-not (Test-Path -LiteralPath $extra)) {
        throw "找不到额外依赖: $extra"
    }
    $classpath += (Resolve-Path -LiteralPath $extra).Path
}
$classpath = @($classpath | Select-Object -Unique)

$srcJava = Join-Path $root "src\main\java"
$srcResources = Join-Path $root "src\main\resources"
if (-not (Test-Path -LiteralPath $srcJava)) { throw "找不到源码目录: $srcJava" }
if (-not (Test-Path -LiteralPath $srcResources)) { throw "找不到资源目录: $srcResources" }
if (-not (Test-Path -LiteralPath (Join-Path $srcResources "plugin.yml"))) {
    throw "缺少 src\main\resources\plugin.yml"
}

$sources = @(Get-ChildItem -LiteralPath $srcJava -Recurse -File -Filter *.java | ForEach-Object FullName)
if ($sources.Count -eq 0) { throw "没有 Java 源文件" }

$buildDir = Join-Path $root "build"
$classes = Join-Path $buildDir "classes"
if (Test-Path -LiteralPath $classes) { Remove-Item -LiteralPath $classes -Recurse -Force }
New-Item -ItemType Directory -Force -Path $classes | Out-Null

$javacArgs = @(
    "-encoding", "UTF-8",
    "-source", "21",
    "-target", "21",
    "-nowarn",
    "-cp", ($classpath -join ";"),
    "-d", $classes
) + $sources
& $javac @javacArgs
if ($LASTEXITCODE -ne 0) { throw "javac 编译失败，退出码 $LASTEXITCODE" }

Get-ChildItem -LiteralPath $srcResources -Force | Copy-Item -Destination $classes -Recurse -Force

$distDir = Join-Path $root "dist"
New-Item -ItemType Directory -Force -Path $distDir | Out-Null
$outJar = Join-Path $distDir ($pluginName + ".jar")
if (Test-Path -LiteralPath $outJar) { Remove-Item -LiteralPath $outJar -Force }
& $jarTool cf $outJar -C $classes .
if ($LASTEXITCODE -ne 0) { throw "jar 打包失败，退出码 $LASTEXITCODE" }

Write-Host "Built $outJar"
