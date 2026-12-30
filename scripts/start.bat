@echo off
rem Starts Tyrian with settings that suit a Minecraft server: memory is only taken when it is needed.
rem Usage: start.bat [memory in GB]     (default 4; leave at least 2 GB for Windows)
setlocal
set MEMORY=%1
if "%MEMORY%"=="" set MEMORY=4
set JAR=
for %%f in (tyrian-*.jar) do set JAR=%%f
if "%JAR%"=="" (
  echo Put this script next to the tyrian-*.jar
  pause
  exit /b 1
)
java -Xms512M -Xmx%MEMORY%G -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=25 -XX:G1PeriodicGCInterval=60000 -XX:+UseG1GC -XX:MaxGCPauseMillis=100 -XX:+UseStringDeduplication -XX:ReservedCodeCacheSize=160M -jar "%JAR%" --nogui
pause
