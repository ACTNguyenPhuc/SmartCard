
@echo off
title Java Smart Card - Check Status

echo ========================================
echo       JAVA SMART CARD STATUS
echo ========================================
echo.

certutil -scinfo

echo.
echo ========================================
echo Press any key to exit...
pause > nul
