@echo off
chcp 65001 >nul
REM ================= 只改下面两行 =================
set "SRC=C:\llama.cpp\install-v7a"
set "JNL=E:\WatchLLM\app\src\main\jniLibs\armeabi-v7a"
REM 产物在 build-v7a 就把 install-v7a 换成 build-v7a
REM 工程在别的盘就把 JNL 换成实际路径
REM =================================================

if not exist "%SRC%\bin\llama-cli" (
    echo [错误] 找不到 %SRC%\bin\llama-cli
    echo 请把本文件顶部 SRC 改成你实际的产物目录
    pause
    exit /b 1
)

if not exist "%JNL%" mkdir "%JNL%"

copy /Y "%SRC%\bin\llama-cli" "%JNL%\libllama-cli.so" >nul
if errorlevel 1 (
    echo [错误] 复制主程序失败
    pause
    exit /b 1
)
echo [OK] llama-cli --^> libllama-cli.so

for /r "%SRC%" %%f in (*.so) do copy /Y "%%~f" "%JNL%\%%~nxf" >nul
echo [OK] 已递归复制全部 *.so

echo.
echo ============ 本目录内容 ============
dir /b "%JNL%"
echo.
echo 验收：必须有 libllama-cli.so 和 libllama-cli-impl.so，总数 10 个以上
echo.
pause
