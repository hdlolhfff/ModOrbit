@echo off
setlocal
cd /d "%~dp0"
if defined JAVA_HOME set "jdkbin=%JAVA_HOME%\bin\"
set "scratch=work\build-%RANDOM%-%RANDOM%"
mkdir "%scratch%\classes" "%scratch%\input" || exit /b 1
if not exist dist mkdir dist
"%jdkbin%javac.exe" -encoding UTF-8 --release 25 -d "%scratch%\classes" src\*.java || goto failed
copy /y inventory.json "%scratch%\classes\" >nul || goto failed
if defined MODORBIT_DEFAULTS_DIR (
    mkdir "%scratch%\classes\game-defaults" || goto failed
    copy /b /y "%MODORBIT_DEFAULTS_DIR%\hotbar.nbt" "%scratch%\classes\game-defaults\hotbar.nbt" >nul || goto failed
    copy /b /y "%MODORBIT_DEFAULTS_DIR%\options.txt" "%scratch%\classes\game-defaults\options.txt" >nul || goto failed
)
if /i "%~1"=="package" if not defined MODORBIT_DEFAULTS_DIR (
    echo Set MODORBIT_DEFAULTS_DIR to the reviewed pair before building a package.
    goto failed
)
"%jdkbin%jar.exe" --create --file "%scratch%\input\ModOrbit.jar" --main-class ModOrbit -C "%scratch%\classes" . || goto failed
"%jdkbin%java.exe" --enable-native-access=ALL-UNNAMED -cp "%scratch%\input\ModOrbit.jar" Tests || goto failed
if defined MODORBIT_DEFAULTS_DIR (
    "%jdkbin%java.exe" -cp "%scratch%\input\ModOrbit.jar" GameDefaults || goto failed
)
copy /y "%scratch%\input\ModOrbit.jar" dist\ModOrbit.jar >nul || goto failed
if /i not "%~1"=="package" goto complete
set "packageDest=%~2"
if not defined packageDest set "packageDest=packages"
"%jdkbin%jpackage.exe" --type app-image --name ModOrbit --app-version 2.1 --input "%scratch%\input" --main-jar ModOrbit.jar --dest "%packageDest%" --add-modules java.desktop,jdk.crypto.ec --java-options "--enable-native-access=ALL-UNNAMED" || goto failed
:complete
powershell -NoProfile -Command "$p=(Resolve-Path -LiteralPath '%scratch%').Path; if ([IO.Path]::GetDirectoryName($p) -eq (Resolve-Path -LiteralPath work).Path) { Remove-Item -LiteralPath $p -Recurse -Force }"
exit /b 0
:failed
echo Build failed. Intermediate files are in %scratch%.
exit /b 1
