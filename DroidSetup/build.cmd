@echo off
rem Builds DroidSetup.exe with the C# compiler of the .NET Framework (part of every Windows 10/11).
rem Usage: build.cmd [output.exe]   (default: ..\Build\DroidSetup.exe)
rem The Termux scripts in termux\ are embedded and written to the phone by step 7.
setlocal
set "CSC=%WINDIR%\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
if not exist "%CSC%" set "CSC=%WINDIR%\Microsoft.NET\Framework\v4.0.30319\csc.exe"
set "OUT=%~1"
if "%OUT%"=="" set "OUT=%~dp0..\Build\DroidSetup.exe"
"%CSC%" /nologo /target:winexe /optimize+ /platform:anycpu /codepage:65001 /win32manifest:"%~dp0app.manifest" /win32icon:"%~dp0DroidSetup.ico" /out:"%OUT%" ^
  /r:System.dll /r:System.Core.dll /r:System.Drawing.dll /r:System.Windows.Forms.dll /r:System.Security.dll ^
  /r:System.IO.Compression.dll /r:System.IO.Compression.FileSystem.dll /r:System.Web.Extensions.dll ^
  /resource:"%~dp0termux\duo-guard.sh",duo-guard.sh /resource:"%~dp0termux\start-duo-guard",start-duo-guard ^
  "%~dp0DroidSetup.cs" "%~dp0..\Shared\windows\DarkUi.cs"
exit /b %ERRORLEVEL%
