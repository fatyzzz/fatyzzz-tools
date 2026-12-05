@echo off
rem Runs build_index.py for the scheduled task: token from token.txt next to this file (or %GH_TOKEN%),
rem output in out\, log in index.log (rotated to index.log.1 above 1 MB).
setlocal
cd /d "%~dp0"
if exist "%~dp0token.txt" set /p GH_TOKEN=<"%~dp0token.txt"
set LOG=%~dp0index.log
if exist "%LOG%" for %%F in ("%LOG%") do if %%~zF GTR 1048576 move /y "%LOG%" "%LOG%.1" >nul
set PY=py -3
where py >nul 2>nul || set PY=python
%PY% "%~dp0build_index.py" %* >>"%LOG%" 2>&1
set CODE=%ERRORLEVEL%
echo exit %CODE% >>"%LOG%"
exit /b %CODE%
