# Shizuku.newProcess is reached by reflection (see ShizukuShell).
-keep class rikka.shizuku.Shizuku { *; }
# Shizuku binder wrapper and system service helper are used with reflection-resolved hidden AIDL interfaces.
-keep class rikka.shizuku.ShizukuBinderWrapper { *; }
-keep class rikka.shizuku.SystemServiceHelper { *; }
