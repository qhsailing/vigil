# Shizuku loads the helper from another process using its class name and constructor.
# Binder transaction IDs and descriptors come from AIDL; methods may be optimized.
-keep class com.vigil.app.SettingsUserService {
    public <init>();
    public <init>(android.content.Context);
}
# Explicit one-time ADB helper invoked via app_process from Settings -> Add via ADB.
-keep class com.vigil.app.GmsGuardAdbHelper {
    public static void main(java.lang.String[]);
}
