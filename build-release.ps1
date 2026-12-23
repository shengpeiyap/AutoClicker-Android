# 打包正式签名的 APK。第一次运行会生成签名密钥。
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

if (-not $env:JAVA_HOME) { $env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr" }
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$keystore = Join-Path $HOME "AndroidKeys\autoclicker-release.jks"

if (-not (Test-Path $keystore)) {
    Write-Host "第一次打包，现在生成签名密钥。请设一个至少 6 位的密码（输入时不会显示），并记下来。"
    New-Item -ItemType Directory -Force (Split-Path $keystore) | Out-Null
    & "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -keystore $keystore -storetype PKCS12 `
        -alias autoclicker -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=AutoClicker"
    if ($LASTEXITCODE -ne 0) { throw "密钥生成失败" }
}

$secure = Read-Host "输入签名密钥密码" -AsSecureString
try {
    $env:AUTOCLICKER_KEYSTORE = $keystore
    $env:AUTOCLICKER_KEY_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR(
        [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure))
    & .\gradlew.bat --no-daemon -q clean assembleRelease
    if ($LASTEXITCODE -ne 0) { throw "打包失败（密码输错也会这样）" }
} finally {
    Remove-Item Env:AUTOCLICKER_KEY_PASSWORD, Env:AUTOCLICKER_KEYSTORE -ErrorAction SilentlyContinue
}

$version = [regex]::Match((Get-Content app\build.gradle.kts -Raw), 'versionName = "([^"]+)"').Groups[1].Value
New-Item -ItemType Directory -Force dist | Out-Null
$apk = "dist\AutoClicker-Android-$version.apk"
Copy-Item app\build\outputs\apk\release\app-release.apk $apk -Force
$apksigner = Get-ChildItem "$sdk\build-tools\*\apksigner.bat" | Select-Object -Last 1
& $apksigner.FullName verify --print-certs $apk
if ($LASTEXITCODE -ne 0) { throw "签名校验失败" }
Write-Host "`n完成：$apk"
Write-Host "请备份密钥文件和密码：$keystore。丢了就无法给已安装的用户发更新。"
