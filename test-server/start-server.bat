@echo off
cd /d "%~dp0"
set "JAVA_EXE=C:\Program Files\Java\jdk-25\bin\java.exe"
if not exist "%JAVA_EXE%" set "JAVA_EXE=C:\Program Files\Eclipse Adoptium\jdk-25.0.1.8-hotspot\bin\java.exe"
if not exist "%JAVA_EXE%" set "JAVA_EXE=java"
"%JAVA_EXE%" -Xms1G -Xmx2G -jar server.jar --nogui
pause
