@echo off
rem Starts Tyrian with settings that suit a Minecraft server.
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
java -Xms%MEMORY%G -Xmx%MEMORY%G -XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=200 -XX:+UnlockExperimentalVMOptions -XX:+DisableExplicitGC -XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M -XX:G1ReservePercent=20 -XX:G1MixedGCCountTarget=4 -XX:InitiatingHeapOccupancyPercent=15 -XX:G1MixedGCLiveThresholdPercent=90 -XX:SurvivorRatio=32 -XX:MaxTenuringThreshold=1 -XX:+PerfDisableSharedMem -XX:+UseStringDeduplication -jar "%JAR%" --nogui
pause
