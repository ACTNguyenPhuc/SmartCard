
@echo off
title Kill Java Card Simulator

echo =====================================
echo     KILL JAVA CARD SIMULATOR
echo =====================================

set PORT=9025

echo [INFO] Checking port %PORT%...

for /f "tokens=5" %%P in ('netstat -ano ^| findstr /R /C:":%PORT% .*LISTENING"') do (
    echo [INFO] Found Simulator PID: %%P
    taskkill /PID %%P /T /F
)

echo.
echo [DONE] Java Card Simulator stopped.
echo =====================================
pause
