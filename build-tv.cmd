@echo off
rem ============================================================
rem  WBOX TV 一键构建（C 盘 SSD 版，2026-12-01）
rem
rem  为什么固定这几个环境变量：
rem  - JAVA_HOME 必须显式指 JDK 17。PATH 里默认的 java 是 21，
rem    AGP 8.1.4 用 21 会报 "Unsupported class file major version"。
rem  - GRADLE_USER_HOME 放 C 盘：E 盘是 5400 转机械硬盘，
rem    依赖缓存/transform 每次构建要读上千个文件，放 HDD 上非常慢。
rem  - SDK 也用 C 盘那份（只拷了 platforms/build-tools/platform-tools）。
rem ============================================================
setlocal

set "JAVA_HOME=C:\AndroidDev\jdk-17.0.2"
set "GRADLE_USER_HOME=C:\AndroidDev\gradle-home"
set "ANDROID_HOME=C:\AndroidDev\sdk"
set "ANDROID_SDK_ROOT=C:\AndroidDev\sdk"

cd /d "%~dp0"

echo [1/2] 构建 release ...
call gradlew.bat assembleRelease --console=plain
if errorlevel 1 (
    echo.
    echo 构建失败，看上面的报错。
    exit /b 1
)

echo.
echo [2/2] 完成：
echo   %~dp0app\build\outputs\apk\release\app-release.apk
endlocal
