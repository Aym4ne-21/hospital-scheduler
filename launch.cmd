@echo off
setlocal
cd /d "%~dp0"
if defined JAVA_HOME (set "JAVA_BIN=%JAVA_HOME%\bin\java.exe") else (set "JAVA_BIN=java")
"%JAVA_BIN%" -version >nul 2>&1
if errorlevel 1 (
  echo Install JDK 17 and set JAVA_HOME before launching.
  exit /b 1
)
call mvnw.cmd --batch-mode --no-transfer-progress -DskipTests -Pjpackage-input package
if errorlevel 1 exit /b %errorlevel%
"%JAVA_BIN%" -cp "scheduler-app\target\scheduler-app-1.0-SNAPSHOT.jar;scheduler-app\target\jpackage-input\*" com.hospitalscheduler.Main %*
exit /b %errorlevel%
