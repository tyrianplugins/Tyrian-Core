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
java -Xms512M -Xmx%MEMORY%G -XX:+UnlockExperimentalVMOptions -XX:+UseG1GC -XX:MinHeapFreeRatio=40 -XX:MaxHeapFreeRatio=60 -XX:G1NewSizePercent=15 -XX:G1PeriodicGCInterval=60000 -XX:+UseStringDeduplication -XX:ReservedCodeCacheSize=160M -jar "%JAR%" --nogui
pause
