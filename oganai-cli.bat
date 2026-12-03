@echo off
setlocal
if exist "%~dp0dist\Oganai\oganai-cli.exe" goto packaged
if exist "%~dp0.tools\jdk\bin\java.exe" goto downloaded
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" goto java_home
java.exe -jar "%~dp0ready\Oganai.jar" --cli %*
set "RC=%ERRORLEVEL%"
if not "%RC%"=="0" echo If Java 21 is not installed, run build.bat first.
exit /b %RC%
:packaged
"%~dp0dist\Oganai\oganai-cli.exe" %*
exit /b %ERRORLEVEL%
:downloaded
"%~dp0.tools\jdk\bin\java.exe" -jar "%~dp0ready\Oganai.jar" --cli %*
exit /b %ERRORLEVEL%
:java_home
"%JAVA_HOME%\bin\java.exe" -jar "%~dp0ready\Oganai.jar" --cli %*
exit /b %ERRORLEVEL%
