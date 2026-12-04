@echo off
setlocal
if /i not "%VSCMD_ARG_TGT_ARCH%"=="x64" (
    >&2 echo Use an x64 Native Tools Command Prompt for Visual Studio with the Windows SDK installed.
    exit /b 1
)
where cl.exe >nul 2>nul
if errorlevel 1 (
    >&2 echo The MSVC compiler is unavailable in this prompt.
    exit /b 1
)
pushd "%~dp0" || exit /b 1
cl /nologo /std:c++17 /EHsc /O2 /MT /W3 /DWIN32_LEAN_AND_MEAN main.cpp /Fe:ExpertMusicGsmtc.exe /link windowsapp.lib ole32.lib
set "EXPERTPVP_NATIVE_BUILD_EXIT=%errorlevel%"
popd
exit /b %EXPERTPVP_NATIVE_BUILD_EXIT%
