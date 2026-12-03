@echo off
chcp 65001 >nul
where node >nul 2>nul
if errorlevel 1 (
  echo 未找到 Node.js，请先安装 Node.js 22.13 或更新版本。
  pause
  exit /b 1
)
node "%~dp0scripts\dev.mjs" --open
if errorlevel 1 (
  pause
  exit /b 1
)
