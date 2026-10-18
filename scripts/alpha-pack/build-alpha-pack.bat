@echo off
rem Double-click: builds "Alpha 1.1.2_01.zip" (an optional texture pack) from Mojang's own jars. Needs Java.
cd /d "%~dp0"
java BuildAlphaPack.java "Alpha 1.1.2_01.zip"
echo.
echo Put Alpha 1.1.2_01.zip in your instance's .minecraft\texturepacks folder, then pick it under Mods and Texture Packs.
pause
