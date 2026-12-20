@echo off
setlocal
chcp 65001 >nul
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0debloat_s9.ps1" %*
set EXITCODE=%ERRORLEVEL%
if not "%EXITCODE%"=="0" (
    echo.
    echo [ERROR] debloat_s9.ps1 exited with code %EXITCODE%.
    pause
)
exit /b %EXITCODE%
