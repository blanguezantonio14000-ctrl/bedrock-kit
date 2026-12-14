@echo off
setlocal
set ROOT=%~dp0..
set OUT=%ROOT%\target\self-test
if exist "%OUT%" rmdir /s /q "%OUT%"
mkdir "%OUT%"
dir /s /b "%ROOT%\src\main\java\*.java" > "%OUT%\main.list"
dir /s /b "%ROOT%\src\test\java\*.java" > "%OUT%\test.list"
javac -encoding UTF-8 -d "%OUT%" @"%OUT%\main.list"
javac -encoding UTF-8 -cp "%OUT%" -d "%OUT%" @"%OUT%\test.list"
java -cp "%OUT%" dev.bedrockkit.AllTests
