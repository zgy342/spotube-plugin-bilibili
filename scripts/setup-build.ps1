# 一键准备构建环境（Windows）
#
# 作用：把 JDK 21 与 Gradle 9.4.1 下载到仓库外的 .toolchain 目录，然后编译出 .smplug。
# 不修改系统环境变量，不写注册表，删掉 .toolchain 即完全还原。
#
# 用法（在仓库根目录）：
#   powershell -ExecutionPolicy Bypass -File scripts/setup-build.ps1
#
# 适用：Windows。Linux/macOS 直接装 JDK 21 后 `chmod +x gradlew && ./gradlew packageProductionPlugin`。

param(
    [string]$ToolchainDir = (Join-Path (Get-Location) '.toolchain'),
    [switch]$SkipBuild
)

$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$jdkUrl   = 'https://mirrors.tuna.tsinghua.edu.cn/Adoptium/21/jdk/x64/windows/OpenJDK21U-jdk_x64_windows_hotspot_21.0.13.1_2.zip'
$gradleUrl = 'https://mirrors.cloud.tencent.com/gradle/gradle-9.4.1-bin.zip'

New-Item -ItemType Directory -Force "$ToolchainDir\dl" | Out-Null

function Fetch($url, $out) {
    if (Test-Path $out) {
        Write-Host "已存在，跳过下载: $out"
        return
    }
    Write-Host "下载 $url"
    Invoke-WebRequest $url -OutFile $out -UseBasicParsing
}

if (-not (Test-Path "$ToolchainDir\jdk")) {
    Fetch $jdkUrl "$ToolchainDir\dl\jdk.zip"
    Write-Host '解压 JDK...'
    Expand-Archive "$ToolchainDir\dl\jdk.zip" -DestinationPath "$ToolchainDir\jdk" -Force
}
$jdkHome = (Get-ChildItem "$ToolchainDir\jdk" -Directory | Select-Object -First 1).FullName
Write-Host "JAVA_HOME = $jdkHome"

if (-not (Test-Path "$ToolchainDir\gradle")) {
    Fetch $gradleUrl "$ToolchainDir\dl\gradle.zip"
    Write-Host '解压 Gradle...'
    Expand-Archive "$ToolchainDir\dl\gradle.zip" -DestinationPath "$ToolchainDir\gradle" -Force
}
$gradleBin = (Get-ChildItem "$ToolchainDir\gradle" -Directory | Select-Object -First 1).FullName

$env:JAVA_HOME = $jdkHome
$env:Path = "$jdkHome\bin;$env:Path"
# Gradle 的 native 库在用户目录下可能被安全软件拦住，指到仓库内更稳
$env:GRADLE_USER_HOME = Join-Path (Get-Location) '.gradle-home'
New-Item -ItemType Directory -Force $env:GRADLE_USER_HOME | Out-Null
# Kotlin 编译器的临时目录同理
$tmp = Join-Path (Get-Location) '.tmp'
New-Item -ItemType Directory -Force $tmp | Out-Null
$env:TEMP = $tmp
$env:TMP = $tmp

& "$jdkHome\bin\java.exe" -version

if ($SkipBuild) {
    Write-Host '环境就绪（已跳过构建）'
    exit 0
}

Write-Host '开始构建 .smplug ...'
& "$gradleBin\bin\gradle.bat" packageProductionPlugin --console=plain
if ($LASTEXITCODE -ne 0) { throw "构建失败，退出码 $LASTEXITCODE" }

$artifact = 'spotube_plugin_bilibili\build\distributions\plugin-production.smplug'
if (Test-Path $artifact) {
    $full = (Resolve-Path $artifact).Path
    Write-Host ''
    Write-Host "构建完成: $full"
    Write-Host ("大小: {0:N1} KB" -f ((Get-Item $full).Length / 1KB))
} else {
    throw "未找到产物 $artifact"
}
