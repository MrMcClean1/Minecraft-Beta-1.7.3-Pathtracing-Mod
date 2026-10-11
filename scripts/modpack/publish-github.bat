@echo off
rem Double-click: publishes release\%1 (default 0.9.0) to GitHub. See publish-github.ps1.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0publish-github.ps1" %*
pause
