# LiteGallery release rules
#
# Remove low-value debug/info/verbose logs in release builds to reduce runtime overhead
# and avoid noisy output on user devices.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Preference sub-screens referenced by android:fragment in res/xml/pref_*.xml
# are instantiated by class name via FragmentFactory at runtime.
-keep public class * extends androidx.preference.PreferenceFragmentCompat {
    public <init>();
}

# SMB-specific keep rules live in proguard-smb.pro, applied only to the `plus` flavor.
