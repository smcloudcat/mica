@echo off
setlocal
set "ROOT=%~dp0"
if "%ANDROID_HOME%"=="" set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"
if not exist "%ANDROID_HOME%\platform-tools\adb.exe" (
  echo [Mica] Android SDK platform-tools not found: %ANDROID_HOME%
  exit /b 1
)
call "%ROOT%gradlew.bat" -p "%ROOT%" assembleDebug --no-daemon
if errorlevel 1 exit /b %errorlevel%
echo [Mica] Debug APK: %ROOT%app\build\outputs\apk\debug\app-debug.apk
