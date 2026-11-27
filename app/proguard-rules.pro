# Keep Room entities & BLE protocol models cleanly obfuscation-safe if R8 is enabled later.
-keepclassmembers class com.thrall.band.data.** { *; }
-keepclassmembers class com.thrall.band.ble.** { *; }
