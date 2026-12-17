@echo off
setlocal
set ROOT=%~dp0..
set OUT=%ROOT%\target\self-test
if exist "%OUT%" rmdir /s /q "%OUT%"
mkdir "%OUT%"
dir /s /b "%ROOT%\src\main\java\*.java" > "%OUT%\main.list"
javac -encoding UTF-8 -d "%OUT%" @"%OUT%\main.list"
javac -encoding UTF-8 -cp "%OUT%" -d "%OUT%" "%ROOT%\src\test\java\dev\bedrockkit\AllTests.java"
java -cp "%OUT%" dev.bedrockkit.AllTests
echo JUnit tests (including DB integration): mvn test
