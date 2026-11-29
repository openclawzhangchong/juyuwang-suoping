@echo off
rem 编译电脑端服务端（使用 Windows 自带的 .NET Framework 编译器，无需安装任何开发工具）
"C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /target:winexe /platform:anycpu /optimize+ /out:"%~dp0..\dist\PCRemoteLock.exe" /r:System.Windows.Forms.dll "%~dp0PCRemoteLock.cs"
echo.
echo 编译完成: %~dp0..\dist\PCRemoteLock.exe
pause
