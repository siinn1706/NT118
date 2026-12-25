@echo off
call "%~dp0infra\scripts\run-service.bat" start_prod.ps1 start_prod %*
exit /b %ERRORLEVEL%
