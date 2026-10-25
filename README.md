# Lawnchair 14

[![Build debug APK](https://github.com/LawnchairLauncher/lawnchair/actions/workflows/ci.yml/badge.svg)](https://github.com/LawnchairLauncher/lawnchair/actions/workflows/ci.yml)
[![Build release APK](https://github.com/LawnchairLauncher/lawnchair/actions/workflows/release_update.yml/badge.svg)](https://github.com/LawnchairLauncher/lawnchair/actions/workflows/release_update.yml)
[![Crowdin](https://badges.crowdin.net/e/188ba69d884418987f0b7f1dd55e3a4e/localized.svg)](https://lawnchair.crowdin.com/lawnchair)
[![Telegram](https://img.shields.io/endpoint?url=https%3A%2F%2Ftg.sumanjay.workers.dev%2Flccommunity)](https://t.me/lccommunity)
[![Discord](https://img.shields.io/discord/803299970169700402?label=server&logo=discord)](https://discord.gg/3x8qNWxgGZ)

<picture>
    <!-- Avoid image being clickable with slight workaround -->
    <!-- ❤️ Credit to Raine for the original mockup on the Lawnchair Discord -->
    <!-- ❤️ Credit to Lawrence Kayku for the current mockup on Unsplash 
            https://unsplash.com/photos/photography-of-green-leaves-ZVKr8wADhpc 
    -->
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/device-frame.png" width="250px">
    <img alt="Google Pixel running Lawnchair Launcher with green wallpaper" src="docs/assets/device-frame.png" width="250px">
</picture>

Lawnchair is a free, open-source home app for Android. Taking Launcher3 — Android’s default home app — as a starting point, it ports Pixel Launcher features and introduces rich options for customization.

This branch houses the codebase of Lawnchair 14, which is currently in beta and is based on Launcher3 from Android 14. For Lawnchair 9 to 13, see the branches with the `9-` to `13-` prefixes, respectively.

## Features

-   Pixel Launcher-like UI with Material You design
-   At a Glance widget with Smartspacer support
-   QuickSwitch support
-   Global Search support
-   Icons, fonts, and colors customization
-   And more!

## Download

See the [releases](https://github.com/LawnchairLauncher/lawnchair/releases) section for the latest
beta build. For development builds with upcoming features & bug fixes, use the nightly builds.

## Contributing

Please visit the [Lawnchair Contributing Guidelines](CONTRIBUTING.md) for information and tips on contributing to Lawnchair.

## Quick links

-   [News](https://t.me/lawnchairci)
-   [Lawnchair on X (formerly Twitter)](https://x.com/lawnchairapp)
-   [Website](https://lawnchair.app)
-   [_XDA_ thread](https://forum.xda-developers.com/t/lawnchair-customizable-pixel-launcher.3627137/)

You can view all our links in the [Lawnchair Wiki](https://github.com/LawnchairLauncher/lawnchair/wiki).

## Keystore & Release Signing Reference

### 1. `rbx_skin_one` (Roblox Skins & Outfits)
- **Keystore File**: `app/rbx-upload-keystore.jks`
- **Keystore Password**: `rbxskin123`
- **Key Alias**: `rbx_upload`
- **Key Password**: `rbxskin123`
- **SHA-256 Fingerprint**: `0E:1C:13:F0:C8:51:D6:86:89:0F:9D:D4:32:E0:BA:FF:84:04:EF:AC:B7:93:63:28:66:03:5B:B9:38:42:9C:96`
- **Owner**: `CN=Roblox Skins, OU=Mobile, O=RBX Studio, L=City, ST=State, C=US`

### 2. `playstore_vn_guide_100` / `vn_pravin_guide` (VN Video Editor Guide)
- **Keystore File**: `app/upload-keystore.jks`
- **Keystore Password**: `vntemplate123`
- **Key Alias**: `upload`
- **Key Password**: `vntemplate123`
- **SHA-256 Fingerprint**: `FD:E2:23:7E:8D:0A:8B:E6:D9:7C:B3:A1:9F:74:AA:B3:76:D6:87:B9:04:7C:AF:82:8B:85:34:25:47:C6:0E:AD`
- **Owner**: `CN=VN Template, OU=Mobile, O=VN, L=City, ST=State, C=US`
