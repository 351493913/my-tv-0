@echo off
chcp 65001 >nul
setlocal

REM ==================== 可自行修改的路径 ====================
REM JDK 17 的安装位置（构建 Android 项目必须 JDK 17+），若填错会自动尝试其它位置
set "JAVA_HOME_CUSTOM=C:\Users\lecoo\.cache\jdk17\jdk-17.0.20.1+1"

REM 是否强制使用 Android SDK 自带的 aapt2
REM 本机缺少 Windows 通用 C 运行库，AGP 自带的 aapt2 起不来，所以设为 1
set "USE_SDK_AAPT2=1"

REM 构建类型：release（正式版，默认）或 debug
REM 双击运行 = release；命令行 build-apk.bat debug = 调试版
set "BUILD_TYPE=%~1"
if "%BUILD_TYPE%"=="" set "BUILD_TYPE=release"
REM =========================================================

for %%i in ("%~dp0.") do set "PROJECT_DIR=%%~fi"

echo.
echo ================ 打包安卓 APK ================

REM ---------- 1. 查找 JDK ----------
set "JDK=%JAVA_HOME_CUSTOM%"
if not exist "%JDK%\bin\java.exe" set "JDK=%USERPROFILE%\.gradle\jdks\jdk17\jdk-17.0.20.1+1"
if not exist "%JDK%\bin\java.exe" set "JDK=%JAVA_HOME%"
if not exist "%JDK%\bin\java.exe" (
    echo [错误] 找不到 JDK 17，请修改脚本顶部的 JAVA_HOME_CUSTOM
    pause
    exit /b 1
)
set "JAVA_HOME=%JDK%"

REM ---------- 2. 查找 Android SDK ----------
if "%ANDROID_HOME%"=="" set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"
set "BUILD_TOOLS=%ANDROID_HOME%\build-tools\34.0.0"
if not exist "%ANDROID_HOME%\platforms" if not exist "%PROJECT_DIR%\local.properties" (
    echo [错误] 找不到 Android SDK，请设置 ANDROID_HOME 环境变量
    pause
    exit /b 1
)

REM ---------- 3. aapt2 兼容处理 ----------
set "AAPT2_ARG="
if "%USE_SDK_AAPT2%"=="1" if exist "%BUILD_TOOLS%\aapt2.exe" set "AAPT2_ARG=-Pandroid.aapt2FromMavenOverride=%BUILD_TOOLS:\=/%/aapt2.exe"

echo [1/3] JDK 路径  : %JAVA_HOME%
echo [2/3] 项目目录  : %PROJECT_DIR%
echo       构建类型  : %BUILD_TYPE%
echo.

REM ---------- 4. 开始构建 ----------
cd /d "%PROJECT_DIR%"
call gradlew.bat assemble%BUILD_TYPE% %AAPT2_ARG% --console=plain
set "BUILD_RESULT=%errorlevel%"

if not "%BUILD_RESULT%"=="0" (
    echo.
    echo [失败] 构建出错，请查看上方日志
    pause
    exit /b 1
)

REM ---------- 5. 复制 APK 到 dist 目录 ----------
set "APK_SRC=%PROJECT_DIR%\app\build\outputs\apk\%BUILD_TYPE%\app-%BUILD_TYPE%.apk"
if not exist "%APK_SRC%" (
    echo [失败] 没有找到产物：%APK_SRC%
    pause
    exit /b 1
)

for /f %%i in ('powershell -NoProfile -Command "Get-Date -Format yyyyMMdd-HHmm"') do set "STAMP=%%i"
set "DIST_DIR=%PROJECT_DIR%\dist"
if not exist "%DIST_DIR%" mkdir "%DIST_DIR%"
set "APK_DST=%DIST_DIR%\my-tv-0_%STAMP%_%BUILD_TYPE%.apk"
copy /y "%APK_SRC%" "%APK_DST%" >nul

echo.
echo [3/3] 构建成功！APK 位置：
echo       %APK_DST%

REM ---------- 6. 校验签名 ----------
if exist "%BUILD_TOOLS%\apksigner.bat" (
    echo.
    echo 签名信息：
    call "%BUILD_TOOLS%\apksigner.bat" verify --print-certs "%APK_DST%"
)

echo.
echo 正在打开输出文件夹...
explorer "%DIST_DIR%"
pause
endlocal