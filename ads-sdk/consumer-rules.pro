# Consumer ProGuard rules for :ads-sdk module
# These rules are applied to the app module when it consumes this library.

# Keep all public API classes in the ads-sdk so the app module can reference them
-keep class app.lawnchair.monetization.AdMobManager { *; }
-keep class app.lawnchair.monetization.AdEnvironment { *; }
-keep class app.lawnchair.monetization.** { *; }

# Keep the Google Mobile Ads SDK classes to prevent ClassCastException
# when the app module interacts with ad objects created in this module
-keep class com.google.android.libraries.ads.mobile.sdk.** { *; }
-keep class com.google.android.ump.** { *; }

# Keep Firebase Analytics referenced by AdMobManager
-keep class com.google.firebase.analytics.FirebaseAnalytics { *; }

# Meta Audience Network mediation
-keep class com.facebook.ads.** { *; }
-dontwarn com.facebook.ads.**
