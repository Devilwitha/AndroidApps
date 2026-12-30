@echo off
rem Builds DroidLink.exe with the C# compiler of the .NET Framework (part of every Windows 10/11).
rem Usage: build.cmd [output.exe]   (default: ..\..\Build\DroidLink.exe)
setlocal
set "CSC=%WINDIR%\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
if not exist "%CSC%" set "CSC=%WINDIR%\Microsoft.NET\Framework\v4.0.30319\csc.exe"
set "OUT=%~1"
if "%OUT%"=="" set "OUT=%~dp0..\..\Build\DroidLink.exe"
"%CSC%" /nologo /target:winexe /optimize+ /platform:anycpu /codepage:65001 /win32manifest:"%~dp0app.manifest" /win32icon:"%~dp0DroidLink.ico" /out:"%OUT%" ^
  /r:System.dll /r:System.Core.dll /r:System.Drawing.dll /r:System.Windows.Forms.dll /r:System.Security.dll ^
  /r:System.IO.Compression.dll /r:System.IO.Compression.FileSystem.dll /r:System.Web.Extensions.dll ^
  "%~dp0DroidLink.cs" "%~dp0Remote.cs" "%~dp0RemoteUi.cs" "%~dp0Desk.cs" "%~dp0DeskNative.cs" "%~dp0DeskUi.cs" "%~dp0..\..\Shared\windows\DarkUi.cs"
exit /b %ERRORLEVEL%
