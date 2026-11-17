# Module-specific R8 rules for :ads-sdk

# Keep AdMob Manager and its interface (used cross-module via reflection/static calls)
-keep class app.lawnchair.monetization.AdMobManager { *; }
-keep class app.lawnchair.monetization.AdEnvironment { *; }
-keep class app.lawnchair.monetization.** { *; }

# Prevent R8 from renaming/removing Google ads SDK classes (prevents ClassCastException across module boundary)
-keep class com.google.android.libraries.ads.mobile.sdk.** { *; }
-keep class com.google.android.ump.** { *; }
