@echo off
setlocal
cd /d "%~dp0"
set "scratch=work\build-%RANDOM%-%RANDOM%"
mkdir "%scratch%\classes" "%scratch%\input" || exit /b 1
if not exist dist mkdir dist
python release\version.py "%scratch%\classes" || exit /b 1
set /p "appVersion="<"%scratch%\classes\modorbit-version.txt" || exit /b 1
powershell -NoProfile -Command "Get-ChildItem src\*.java | Where-Object { $_.Name -notmatch '(Tests|Checks|Fixtures|PinnedDirectory|SqliteFixture|GuiTest|Integration|SettingsTransfer|Live|SlugTest)\.java$' } | ForEach-Object { 'src/' + $_.Name } | Set-Content -Encoding ascii '%scratch%\sources.txt'" || exit /b 1
python loader_dependencies.py "%scratch%\classes" || exit /b 1
javac -cp "%scratch%\classes" -proc:none --release 25 -encoding UTF-8 -d "%scratch%\classes" @"%scratch%\sources.txt" windows\PinnedDirectory.java || exit /b 1
if exist "presets\1.21.11\hotbar.nbt" (
    mkdir "%scratch%\classes\presets\1.21.11" || exit /b 1
    copy /y "presets\1.21.11\hotbar.nbt" "%scratch%\classes\presets\1.21.11\hotbar.nbt" >nul || exit /b 1
)
jar --create --file "%scratch%\input\ModOrbit.jar" --main-class ModOrbit -C "%scratch%\classes" . inventory.json || exit /b 1
copy /y "%scratch%\input\ModOrbit.jar" dist\ModOrbit.jar >nul || exit /b 1
if /i not "%~1"=="package" exit /b 0
java -Djava.awt.headless=true release\PackageIcon.java "%appVersion%" "%scratch%\ModOrbit.ico" || exit /b 1
jpackage --type app-image --icon "%scratch%\ModOrbit.ico" --name ModOrbit --app-version "%appVersion%" --input "%scratch%\input" --main-jar ModOrbit.jar --dest "%scratch%\image" --add-modules java.desktop,jdk.crypto.ec --java-options "--enable-native-access=ALL-UNNAMED" --java-options "-XX:TieredStopAtLevel=1" || exit /b 1
python standalone\build.py --image "%scratch%\image\ModOrbit" --version "%appVersion%" --icon "%scratch%\ModOrbit.ico" --output "dist\Mod-Orbit-Version-%appVersion%.exe" || exit /b 1
