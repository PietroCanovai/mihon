@echo off
rem Fork: double-click to build MyMihon.apk, signed with the release key. The work is in build-apk.ps1.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0build-apk.ps1"
pause
