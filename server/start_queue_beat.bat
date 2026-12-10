@echo off
call "%~dp0infra\scripts\run-service.bat" start_queue_beat.ps1 queue-beat %*
exit /b %ERRORLEVEL%
