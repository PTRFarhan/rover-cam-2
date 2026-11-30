@echo off
setlocal EnableExtensions EnableDelayedExpansion
title RoverCam - Publish dan Build ke GitHub
cd /d "%~dp0"
set "RILIS=0"
if /i "%~1"=="rilis" set "RILIS=1"

echo ============================================================
echo   RoverCam : publish ke GitHub dan build APK otomatis
echo ============================================================
echo.

REM ---------- 1. Pastikan Git dan GitHub CLI terpasang ----------
set "PATH=%PATH%;%ProgramFiles%\Git\cmd;%ProgramFiles%\GitHub CLI;%LocalAppData%\Programs\GitHub CLI"

where git >nul 2>&1
if errorlevel 1 call :INSTALL Git.Git "Git"
where gh >nul 2>&1
if errorlevel 1 call :INSTALL GitHub.cli "GitHub CLI"

where git >nul 2>&1 || goto NOTOOLS
where gh >nul 2>&1 || goto NOTOOLS

REM ---------- 2. Login GitHub (bisa ganti akun) ----------
:LOGIN
gh auth status -h github.com >nul 2>&1
if not errorlevel 1 goto LOGGEDIN
echo.
echo [LOGIN] Browser akan terbuka ke halaman login GitHub.
echo         Salin kode 8 karakter yang muncul di bawah, tempel di browser, lalu Authorize.
echo.
gh auth login -h github.com -p https -w -s workflow
if errorlevel 1 goto LOGINFAIL

:LOGGEDIN
set "GHUSER="
for /f "delims=" %%i in ('gh api user -q .login 2^>nul') do set "GHUSER=%%i"
if "%GHUSER%"=="" goto LOGINFAIL
echo.
echo Login sebagai akun GitHub: %GHUSER%
echo.
echo   [1] Publish dan build  (otomatis dipilih dalam 8 detik)
echo   [2] Ganti config Firebase, lalu publish dan build
echo   [3] Ganti akun GitHub
echo   [4] Publish, build, lalu buat rilis versi baru di halaman Releases
if "%RILIS%"=="1" echo   Mode rilis aktif dari rilis-github.bat
set "EDITFB=0"
choice /c 1234 /t 8 /d 1 /m "Pilih"
if errorlevel 4 (set "RILIS=1") else if errorlevel 3 (goto SWITCH) else if errorlevel 2 set "EDITFB=1"

REM Izin "workflow" wajib agar file .github/workflows bisa di-push
gh auth status -h github.com 2>&1 | findstr /i "workflow" >nul
if errorlevel 1 (
  echo Menambah izin workflow, browser akan terbuka sekali lagi...
  gh auth refresh -h github.com -s workflow
)
gh auth setup-git >nul 2>&1

REM ---------- 3. Pengaturan otomatis (disimpan di .publish.cfg agar tetap sama) ----------
set "REPO="
if exist ".publish.cfg" for /f "usebackq tokens=1,* delims==" %%a in (".publish.cfg") do set "%%a=%%b"
REM Repo publik, karena GitHub Pages gratis hanya untuk repo publik
set "VIS=public"
if not "%REPO%"=="" goto CFGSAVE
REM Cari nama repo yang belum dipakai: rover-cam, rover-cam-2, dst
set "REPO=rover-cam"
set /a N=1
:FINDNAME
gh repo view "%GHUSER%/%REPO%" >nul 2>&1
if errorlevel 1 goto CFGSAVE
set /a N+=1
set "REPO=rover-cam-%N%"
if %N% GEQ 20 goto FAIL
goto FINDNAME
:CFGSAVE
> ".publish.cfg" (
  echo REPO=%REPO%
)
set "FULL=%GHUSER%/%REPO%"
echo.
echo Repo     : https://github.com/%FULL%  [publik]
echo.

REM ---------- 4. Siapkan repo lokal ----------
if not exist ".git" (
  git init -q
  git checkout -q -b main
)
git config user.name >nul 2>&1 || git config user.name "%GHUSER%"
set "GHID="
for /f "delims=" %%i in ('gh api user -q .id 2^>nul') do set "GHID=%%i"
git config user.email >nul 2>&1 || git config user.email "%GHID%+%GHUSER%@users.noreply.github.com"

REM ---------- 5. Buat repo di GitHub jika belum ada ----------
gh repo view "%FULL%" >nul 2>&1
if errorlevel 1 (
  echo Membuat repo %FULL% ...
  gh repo create "%FULL%" --%VIS% --description "RoverCam: kamera Android untuk rover ArduRover"
  if errorlevel 1 goto FAIL
)
git remote get-url origin >nul 2>&1
if errorlevel 1 (git remote add origin "https://github.com/%FULL%.git") else (git remote set-url origin "https://github.com/%FULL%.git")
REM Tampilan repo: deskripsi, link web viewer, topik
gh repo edit "%FULL%" --description "Kamera live HP Android untuk rover ArduRover: WiFi/4G/Bluetooth auto switching, HUD kompas dan minimap, rekam, deteksi objek" --homepage "https://%GHUSER%.github.io/%REPO%/" --add-topic android,webrtc,ardupilot,ardurover,rover,robotics,firebase,camera,kotlin,leaflet --enable-wiki=false --enable-projects=false >nul 2>&1 && echo [ok] Deskripsi, link, dan topik repo diperbarui
REM Folder hasil ekstrak zip baru belum punya riwayat git: sambungkan ke riwayat repo di GitHub
git rev-parse --verify HEAD >nul 2>&1
if errorlevel 1 (
  git fetch -q origin main >nul 2>&1
  if not errorlevel 1 (
    git reset -q --soft FETCH_HEAD
    echo [ok] Folder ini disambungkan ke riwayat repo %FULL%
  )
)

REM ---------- 6. Secrets dan variable ----------
if not exist "firebase-config.txt" (
  > "firebase-config.txt" echo // Tempel objek firebaseConfig dari Firebase Console di bawah ini, simpan, lalu tutup Notepad.
)
if "%EDITFB%"=="1" (
  echo Notepad terbuka: ganti isi config Firebase, simpan Ctrl+S, lalu tutup Notepad untuk lanjut.
  notepad "firebase-config.txt"
)
findstr /c:"apiKey" "firebase-config.txt" >nul 2>&1
if errorlevel 1 (
  echo [i] firebase-config.txt kosong, dipakai config dari web/config.js. Pilih menu 2 untuk menggantinya.
) else (
  gh secret set FIREBASE_WEB_CONFIG -R "%FULL%" < "firebase-config.txt" && echo [ok] Secret FIREBASE_WEB_CONFIG
)

REM Keystore debug tetap supaya update APK bisa install menimpa versi lama
where keytool >nul 2>&1
if not errorlevel 1 call :KEYSTORE

REM GitHub Pages mode "GitHub Actions" untuk web viewer
gh api -X POST "repos/%FULL%/pages" -f build_type=workflow >nul 2>&1
gh api -X PUT "repos/%FULL%/pages" -f build_type=workflow >nul 2>&1

REM ---------- 7. Commit dan push ----------
REM catat run terakhir supaya nanti yang ditunggu benar benar run yang baru
set "PREVID=none"
for /f "delims=" %%i in ('gh run list -R "%FULL%" --workflow build-apk.yml -L 1 --json databaseId -q ".[0].databaseId" 2^>nul') do set "PREVID=%%i"
git add -A
git diff --cached --quiet
if errorlevel 1 (
  git commit -q -m "Update RoverCam %date% %time%"
  set "NEWCOMMIT=1"
) else (
  set "NEWCOMMIT=0"
)
echo Mengunggah ke GitHub...
git push -u origin main
if errorlevel 1 goto FAIL
if "%NEWCOMMIT%"=="0" (
  echo Tidak ada perubahan file, build dijalankan manual...
  gh workflow run build-apk.yml -R "%FULL%" --ref main >nul 2>&1
  gh workflow run deploy-web.yml -R "%FULL%" --ref main >nul 2>&1
)

REM ---------- 8. Buka browser dan tunggu build ----------
echo Menunggu GitHub Actions memulai build baru...
set "RUNID="
set /a TRY=0
:WAITRUN
timeout /t 5 /nobreak >nul
set /a TRY+=1
set "CUR="
for /f "delims=" %%i in ('gh run list -R "%FULL%" --workflow build-apk.yml -L 1 --json databaseId -q ".[0].databaseId" 2^>nul') do set "CUR=%%i"
if not "%CUR%"=="" if not "%CUR%"=="%PREVID%" set "RUNID=%CUR%"
if "%RUNID%"=="" if %TRY% LSS 24 goto WAITRUN
if "%RUNID%"=="" (
  start "" "https://github.com/%FULL%/actions"
  echo Build baru belum terdeteksi setelah 2 menit. Pantau di browser yang sudah terbuka.
  goto DONE
)
start "" "https://github.com/%FULL%/actions/runs/%RUNID%"
echo Build berjalan, lihat juga di browser. Biasanya 4 sampai 8 menit...
gh run watch %RUNID% -R "%FULL%" --exit-status --interval 10
if errorlevel 1 goto BUILDFAIL

if exist "hasil-apk" rmdir /s /q "hasil-apk"
gh run download %RUNID% -R "%FULL%" -n RoverCam-apk -D "hasil-apk"
if errorlevel 1 goto DONE
echo.
echo ============================================================
echo   BERHASIL. APK ada di folder hasil-apk
echo   Web viewer : https://%GHUSER%.github.io/%REPO%/
echo ============================================================
explorer "hasil-apk"
if "%RILIS%"=="1" goto RILIS
goto DONE

REM ================= rilis versi baru =================
:RILIS
set "LAST="
for /f "delims=" %%i in ('gh release list -R "%FULL%" -L 1 --json tagName -q ".[0].tagName" 2^>nul') do set "LAST=%%i"
if "%LAST%"=="" set "NEXT=v2.0.0" & goto TAGIT
for /f "tokens=1-3 delims=v." %%a in ("%LAST%") do (set "MA=%%a" & set "MI=%%b" & set "PA=%%c")
set /a PA+=1
set "NEXT=v%MA%.%MI%.%PA%"
:TAGIT
echo.
echo Membuat rilis %NEXT% ...
set "PREVID=none"
for /f "delims=" %%i in ('gh run list -R "%FULL%" --workflow build-apk.yml -L 1 --json databaseId -q ".[0].databaseId" 2^>nul') do set "PREVID=%%i"
git tag -f %NEXT% >nul 2>&1
git push origin %NEXT%
if errorlevel 1 goto FAIL
set "RUNID="
set /a TRY=0
:WAITREL
timeout /t 5 /nobreak >nul
set /a TRY+=1
set "CUR="
for /f "delims=" %%i in ('gh run list -R "%FULL%" --workflow build-apk.yml -L 1 --json databaseId -q ".[0].databaseId" 2^>nul') do set "CUR=%%i"
if not "%CUR%"=="" if not "%CUR%"=="%PREVID%" set "RUNID=%CUR%"
if "%RUNID%"=="" if %TRY% LSS 24 goto WAITREL
if "%RUNID%"=="" (
  start "" "https://github.com/%FULL%/actions"
  echo Build rilis belum terdeteksi. Pantau di browser.
  goto DONE
)
echo Build rilis berjalan, biasanya 4 sampai 8 menit...
gh run watch %RUNID% -R "%FULL%" --exit-status --interval 10
if errorlevel 1 goto BUILDFAIL
echo.
echo ============================================================
echo   RILIS %NEXT% SELESAI
echo   https://github.com/%FULL%/releases/tag/%NEXT%
echo ============================================================
start "" "https://github.com/%FULL%/releases/tag/%NEXT%"
goto DONE

REM ================= subrutin =================
:INSTALL
echo %~2 belum terpasang, memasang lewat winget...
winget install --id %1 -e --silent --accept-source-agreements --accept-package-agreements
exit /b

:KEYSTORE
set "KSDIR=%USERPROFILE%\.rovercam"
set "KS=%KSDIR%\debug.keystore"
if not exist "%KSDIR%" mkdir "%KSDIR%"
if not exist "%KS%" keytool -genkeypair -keystore "%KS%" -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" >nul 2>&1
if not exist "%KS%" exit /b
powershell -NoProfile -Command "[Convert]::ToBase64String([IO.File]::ReadAllBytes('%KS%'))" > "%TEMP%\rovercam_ks.b64"
gh secret set DEBUG_KEYSTORE_BASE64 -R "%FULL%" < "%TEMP%\rovercam_ks.b64" >nul 2>&1 && echo [ok] Secret DEBUG_KEYSTORE_BASE64
del "%TEMP%\rovercam_ks.b64" >nul 2>&1
exit /b

:SWITCH
gh auth logout -h github.com -u "%GHUSER%" >nul 2>&1
echo.
echo Browser akan membuka halaman logout GitHub. Keluar dari akun lama,
echo masuk ke akun yang benar, lalu kembali ke jendela ini.
start "" "https://github.com/logout"
pause
goto LOGIN

:LOGINFAIL
echo.
echo Login gagal atau dibatalkan.
choice /c YN /m "Coba login lagi? Y=Ya, N=Keluar"
if errorlevel 2 goto END
goto LOGIN

:NOTOOLS
echo.
echo Git atau GitHub CLI belum bisa dipakai. Tutup jendela ini lalu jalankan ulang
echo file ini. Jika tetap gagal, pasang manual:
echo   https://git-scm.com/download/win
echo   https://cli.github.com
goto END

:BUILDFAIL
echo.
echo Build GAGAL. Log error disimpan ke build-error.txt
gh run view %RUNID% -R "%FULL%" --log-failed > "build-error.txt" 2>&1
notepad "build-error.txt"
goto END

:FAIL
echo.
echo Proses berhenti karena ada error di atas.
goto END

:DONE
echo.
echo Selesai. Klik file ini lagi kapan saja untuk publish dan build ulang.

:END
echo.
pause
endlocal
