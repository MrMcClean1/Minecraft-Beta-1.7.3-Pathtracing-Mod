@echo off
rem Double-click: publishes release\%1 (default 1.0.0) to GitHub. See publish-github.ps1.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0publish-github.ps1" %*
pause
