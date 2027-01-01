@echo off
setlocal
"%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoLogo -NoProfile -STA -File "%~dp0scripts\Live-Input.ps1"
if errorlevel 1 (
  echo Daybook could not start. Check Node.js 22+, Android platform-tools, and PowerShell permissions.
  pause
  exit /b 1
)
