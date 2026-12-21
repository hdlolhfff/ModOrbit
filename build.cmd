@echo off
setlocal
cd /d "%~dp0"
if not exist work\classes mkdir work\classes
if not exist dist mkdir dist
javac -encoding UTF-8 --release 21 -d work\classes src\*.java || exit /b 1
copy /y inventory.json work\classes\ >nul || exit /b 1
jar --create --file dist\ModOrbit.jar --main-class ModOrbit -C work\classes . || exit /b 1
java -cp dist\ModOrbit.jar Tests || exit /b 1
if "%1"=="package" jpackage --type app-image --name ModOrbit --input dist --main-jar ModOrbit.jar --dest packages --add-modules java.desktop,jdk.crypto.ec
