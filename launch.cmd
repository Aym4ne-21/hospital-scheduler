@echo off
setlocal
cd /d "%~dp0"
if not exist scheduler-app\target\jpackage-input call mvnw.cmd --batch-mode --no-transfer-progress -DskipTests -Pjpackage-input package
if errorlevel 1 exit /b %errorlevel%
if defined JAVA_HOME (set "JAVA_BIN=%JAVA_HOME%\bin\java.exe") else (set "JAVA_BIN=java")
"%JAVA_BIN%" -cp "scheduler-app\target\scheduler-app-1.0-SNAPSHOT.jar;scheduler-app\target\jpackage-input\*" com.hospitalscheduler.Main %*
