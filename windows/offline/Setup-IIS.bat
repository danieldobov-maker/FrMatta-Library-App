@echo off
rem Sets up the library as a local IIS web site (runs Setup-IIS.ps1 as administrator).
powershell -NoProfile -ExecutionPolicy Bypass -Command "Start-Process powershell -Verb RunAs -ArgumentList '-NoProfile -ExecutionPolicy Bypass -NoExit -File \"%~dp0Setup-IIS.ps1\"'"
