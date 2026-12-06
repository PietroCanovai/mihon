@echo off
rem Fork: builds My Mihon into MyMihon.apk next to this file. It's a release build signed with this
rem computer's debug key, like the builds already installed, so it updates the app and keeps its data.
cd /d "%~dp0"
set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr"
call "%~dp0gradlew.bat" :app:assembleRelease || goto :end
copy /y app\build\outputs\apk\release\app-universal-release.apk MyMihon.apk >nul || goto :end
echo.
echo Ready: %CD%\MyMihon.apk
:end
pause
