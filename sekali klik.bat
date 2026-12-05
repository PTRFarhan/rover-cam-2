@echo off
REM ============================================================
REM  SEKALI KLIK: login GitHub lewat browser (otomatis), lalu
REM  publish kode, build APK, dan buat rilis baru di halaman
REM  Releases repo ini. Jalankan file ini kapan saja untuk update.
REM ============================================================
call "%~dp0publish-github.bat" rilis
