@echo off
chcp 65001 >nul
title ScreenLink
cd /d "%~dp0"
echo.
echo   Starting ScreenLink...
echo.
powershell -NoProfile -ExecutionPolicy Bypass -NoExit -File "%~dp0server.ps1"
