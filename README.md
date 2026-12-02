# PvP WinLock

A lightweight, client-side Minecraft Fabric mod for Windows that disables the Windows key (`VK_LWIN` and `VK_RWIN`) during active gameplay so accidental presses near Left Alt during PvP never open the Start Menu or minimize your game.

## How It Works
- **Blocked during active play:** Whenever you are in a world/server, have no GUI or menu open, and the Minecraft window is focused, pressing Left or Right Windows key is safely swallowed.
- **Works normally everywhere else:** Pressing `Esc` (Pause Menu), opening Inventory/Chat/Chests, or being on the Title Screen, Server List, or World Creation screen immediately restores normal Windows key behavior.
- **Crash-safe:** Automatically unhooks on client exit, JVM shutdown, or if the game thread stalls for more than 2 seconds.

## Building
Run `gradlew.bat build` in the root folder. The compiled mod JAR will be output to `build/libs/pvp-winlock-1.0.0.jar`.
