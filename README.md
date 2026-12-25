<div align="center">

<img src="docs/logo.svg" width="120" alt="Scaffandor logo">

# Scaffandor

**Turn any website into its own Android app, with ad blocking and userscripts built in.**

[![Download APK](https://img.shields.io/badge/Download%20APK-10b981?style=for-the-badge&logo=android&logoColor=white)](https://github.com/elsu3ian/scaffandor/releases)

[![Latest release](https://img.shields.io/github/v/release/elsu3ian/scaffandor?label=release&color=10b981)](https://github.com/elsu3ian/scaffandor/releases)
[![Build](https://img.shields.io/github/actions/workflow/status/elsu3ian/scaffandor/build-apk.yml?branch=main&label=build)](https://github.com/elsu3ian/scaffandor/actions/workflows/build-apk.yml)
![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white)
[![License: PolyForm Noncommercial](https://img.shields.io/badge/license-PolyForm%20Noncommercial-blue)](LICENSE)

[Download](#installation) · [Features](#features) · [Userscripts](#userscripts) · [Privacy](#privacy) · [Build from source](#building-from-source) · [License](#license)

</div>

---

## Overview

Scaffandor is a native Android container for web apps. Add a site once and it gets its own place on your shelf and its own task in Recents. It opens without browser bars and behaves like any other app.

It's like installing a site as a PWA, but it works for any site, including ones that don't offer a PWA, and each app can keep its own login. An ad blocker, a Tampermonkey-style userscript engine, background playback with proper media controls, and a tabbed browser are all included. There are no accounts and no analytics.

If you've used Hermit or Native Alpha, Scaffandor does the same job, with ad blocking and userscripts built in.

> [!NOTE]
> Scaffandor used to be called **Scraffold**. It's the same app. If something breaks, please [report it](https://github.com/elsu3ian/scaffandor/issues).

## Features

### Web apps

- **Its own app:** each site gets a shelf icon, an entry in Recents, and a full-screen window without browser bars.
- **Opens and closes like a real app:** leave an app and your page is still there when you come back. Close it, from Recents or by pressing back all the way out, and it starts fresh next time.
- **Shared or separate logins:** apps share sign-ins by default, so signing in once works everywhere. Turn on **Separate login** for an app to keep a second account in it.
- **Per-app settings:** address, icon, JavaScript, cookies, ad blocking, fullscreen, desktop mode, zoom, data saver, location, camera, microphone, and protected media.
- **Force dark mode and custom CSS:** darken a site that has no dark theme, or restyle it yourself, one app at a time.
- **Allowed extra domains:** list other sites, such as a sign-in page, that should open inside the app.
- **Site notifications:** while an app is running, its site's notifications arrive as normal Android ones.
- **Find in page,** in your apps and in the browser.
- **Clear cache or clear data** for one app from its hold menu, without touching the others.
- **Page and font size:** set for each app.
- **Keyboard shortcuts:** Ctrl+R or F5 to reload, Ctrl+F to find, and Alt with the left or right arrow to go back or forward.
- **Side bubble:** a floating button for reload, home, ad blocking, scripts, text size, desktop mode, and switching between apps.

### App lock

- Ask for your fingerprint, face, or screen lock before Scaffandor opens, or only for the apps you choose.
- Locks again as soon as you leave, or after 1, 5, or 15 minutes.
- Can hide locked screens in Recents, which blocks screenshots of them too.

### Background playback

- Audio and video keep playing after you leave the app.
- The notification and lock screen show the title, the channel or artist, and the cover, with a seek bar.
- Previous and next skip tracks on sites with playlists, and jump 10 seconds back or forward everywhere else.
- Leave an app while its video is fullscreen and it carries on in a small Picture-in-Picture window.
- Playback pauses when your headphones are unplugged or disconnect.

### Skipping parts of YouTube videos

- Skips sponsors, intros, reminders to subscribe, the parts of music videos that aren't music, and more, as marked by viewers on [SponsorBlock](https://sponsor.ajay.app).
- Off until you pick what to skip, in the YouTube app's own settings under **Skip parts of videos**.
- Every skip can be undone. Videos nobody has marked play as usual.

### App-like YouTube

- Videos slide up over the page you're on. Swipe one down, or press back, and it shrinks to a small player that keeps playing while you browse.
- Swipe the small player up, or tap it, to bring the video back, and swipe it down to close it.
- Turn the phone, or tap the full screen button, and the video fills the screen.
- Hides the buttons and popups that send you to YouTube's own app, and stops taps from flashing or selecting text.
- Starts videos at the quality you choose, from 360p to 4K.
- Turn it on in the YouTube app's own settings, under **App-like YouTube**.

### Desktop mode

- Asks sites for their desktop version, the way Chrome on a phone does.
- On some sites, Cloudflare's "Verify you are human" check keeps coming back in desktop mode, because Android's WebView names the app in every request. If it comes back three times within two minutes, Scaffandor offers that site's mobile version instead, still laid out at desktop width.

### Sites that block apps

- When Cloudflare refuses to show a site inside an app, Scaffandor offers to open it in Chrome, Brave, or Microsoft Edge.
- You can set an app to always open that way, and pick the browser in **Settings**.

### Usage

- **Screen time:** how long each app was open, by hour, day, week, 14 days, month, or year.
- **Battery:** an estimate of how much battery each app used while it was open. For exact numbers, Android's own battery screen is one tap away.

### Home screen and shelf

- **Folder widget:** a 2x2 home screen folder. Three big icons open apps directly, and the small icons open a panel with every app.
- **Three layouts:** icons, grid, or list, picked with the customize button.
- **Categories:** sort apps into groups such as Social or Work, and show one group at a time.
- **Shortcuts:** put a single app on your home screen from its hold menu.
- **Share to Scaffandor:** share a link from any app to open it in the browser or add it to your shelf.
- **Your order:** sort by recent use, name, or date added, or drag apps into a custom order. The widget follows the same order.
- **Themes:** change the accent colour and background.
- **Refresh rate:** ask for 60, 90 or 120 Hz, or Adaptive, on phones that let apps choose. Rates a phone can't do are greyed out.
- **A short guide** on first run, and again any time from Settings.

### Ad blocker

- Off until you turn it on, with a plain explanation of what it does first.
- Uses EasyList, EasyPrivacy, uBlock Origin's lists, Peter Lowe's list, and AdGuard Mobile, downloaded from their publishers and refreshed every few days.
- Blocks network requests, including those from service workers, and hides leftover page elements using each list's per-site rules.
- **Hide an element** on any page, and bring back what you hid with one tap. Your own rules live in **My filters**.
- Can be turned on or off for each app.

The filter engine is Brave's [adblock-rust](https://github.com/brave/adblock-rust), built into the app. Scaffandor is not uBlock Origin, which can't run inside an Android WebView.

### Browser

- Tabs that restore after the app closes.
- Incognito tabs that stay out of your history. Their cookies and data are erased when you close the last one, which needs a recent Android System WebView.
- History with a clear button.
- Add the current page to your shelf in one tap.

### Userscripts

- Scripts run at document start, before the page's own code.
- Includes a script manager, an in-app editor, and a console that shows what scripts log.
- Script updates that want more access ask you first.
- Tampermonkey and Greasemonkey metadata and APIs are supported. See [Userscripts](#userscripts).

### Everything else

- Export and import your web apps, scripts, filters, and settings as a backup file. Logins aren't included, for your safety.
- Optional multi-finger gestures for reloading, moving through pages, and switching apps.
- Automatic cache clearing at 300 MB that keeps your logins and cookies.
- A pop-up when a new version is out, and an update check in the About screen.

## Installation

Requires **Android 8.0 (API 26)** or newer.

1. Download `Scaffandor-app-release.apk` from the newest release on the [releases page](https://github.com/elsu3ian/scaffandor/releases).
2. Open the file and allow installs from that source if Android asks.
3. Tap **+** on the shelf and add your first site.

To get updates straight from GitHub, add `https://github.com/elsu3ian/scaffandor` to [Obtainium](https://github.com/ImranR98/Obtainium). Scaffandor also tells you about new versions by itself.

> [!IMPORTANT]
> **Coming from 1.2.0-beta or older?** From 1.2.1 on, Scaffandor has a new app ID, so Android installs it next to the old one instead of over it. Export a backup in the old app's **Settings**, install the new version, import the backup, then uninstall the old one. You'll need to sign in to your sites again, and set up app locks, categories, dark mode, custom CSS and extra domains again. This happens only once: later updates install over 1.2.1.

### Adding the folder widget

Hold an empty spot on your home screen, then choose **Widgets → Scaffandor → App folder**. The steps vary slightly between launchers.

## Userscripts

Install a script from a `.user.js` link or write one in the built-in editor. Scripts run on any web app or page their metadata matches.

| Type | Supported |
| --- | --- |
| Metadata | `@match`, `@include`, `@exclude`, `@run-at`, `@require`, `@resource`, `@connect` |
| Storage | `GM_getValue`, `GM_setValue`, `GM_deleteValue`, `GM_listValues`, `GM_getValues`, `GM_setValues`, `GM_deleteValues`, `GM_addValueChangeListener`, `GM_removeValueChangeListener` |
| Page | `GM_addStyle`, `GM_addElement`, `GM_setClipboard`, `GM_notification`, `GM_openInTab`, `GM_download` |
| Network | `GM_xmlhttpRequest`, `GM.xmlHttpRequest` |
| Resources | `GM_getResourceText`, `GM_getResourceURL` |
| Menu and info | `GM_registerMenuCommand`, `GM_unregisterMenuCommand`, `GM_info`, `GM_log` |

Only install scripts you trust. A userscript can read and change everything on the pages it runs on.

## Privacy

Scaffandor has no accounts, analytics, or crash reporting. Your apps, history, logins, and usage numbers stay on your device.

Apart from the sites you open, the app itself only connects to:

| Destination | Why |
| --- | --- |
| Filter list publishers | Downloading ad blocker lists every few days |
| GitHub | Checking for updates, and the ad blocker's helper scripts from Brave's adblock-resources |
| jsDelivr | The ad blocker's helper scripts from uBlock Origin |
| The sites you add | Fetching their icons |
| The cover a page names | Showing it in the media notification |
| SponsorBlock | Finding the parts to skip in a YouTube video, only if you turn that on. It gets the first four characters of a code made from the video's ID, which many videos share, not the ID itself |

Searches typed into the browser's address bar go to Google, or to the search engine you pick. If you turn on search suggestions, so does what you type there as you type it, except addresses and anything in incognito tabs. Sites you visit can still see your traffic, as they would in any browser.

## Building from source

You'll need **JDK 17**, the **Android SDK** with API 35 and the NDK, and **Rust** with [cargo-ndk](https://github.com/bbqsrc/cargo-ndk) for the ad blocker's engine.

```bash
git clone https://github.com/elsu3ian/scaffandor.git
cd scaffandor

# The ad blocker's engine, built into the app's native libraries
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
cd native/adblock
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -P 26 -o ../../app/src/main/jniLibs build --release
cd ../..

./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

A release build (`./gradlew assembleRelease`) is signed with your own key if you point `SCRAFFOLD_SIGNING_PROPERTIES` at a `keystore.properties` file, and with the debug key otherwise. Either way it can't update the official releases, which are signed with a key only the maintainer holds.

### Built with

| | |
| --- | --- |
| Language | Kotlin 2.0 and Java 17, with Rust for the ad blocker's engine |
| Target | Android 15 (API 35), minimum Android 8.0 (API 26) |
| Web engine | Android WebView with AndroidX WebKit |
| Ad blocking | Brave's adblock-rust |
| Storage | Room (SQLite) |
| Networking | OkHttp |
| UI | Android Views, Material 3 |

## Contributing

Bug reports and suggestions are welcome in [Issues](https://github.com/elsu3ian/scaffandor/issues). For a bug, please include your Android version, your device, and the site involved. See the [changelog](CHANGELOG.md) for what has changed in each version.

## Acknowledgements

Ad blocking is possible thanks to Brave's [adblock-rust](https://github.com/brave/adblock-rust) and [adblock-resources](https://github.com/brave/adblock-resources), and to the people who maintain [EasyList](https://easylist.to), [uBlock Origin's filter lists](https://github.com/uBlockOrigin/uAssets), [Peter Lowe's list](https://pgl.yoyo.org/adservers/), and [AdGuard's filters](https://github.com/AdguardTeam/AdguardFilters).

The parts to skip in YouTube videos come from [SponsorBlock](https://sponsor.ajay.app) and the viewers who mark them, under [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/).

## License

Copyright (c) 2026 elsu3ian. Scaffandor's own code is licensed under the [PolyForm Noncommercial License 1.0.0](LICENSE).

In short: you may use, study, change, and share Scaffandor for personal and other noncommercial purposes, as long as you keep the license and its copyright notice with it. You may not sell it or use it commercially. This is a summary; the [LICENSE](LICENSE) file is what applies.

### The name

"Scaffandor" and its icon are the name and mark of this project. Building it for yourself is fine as it is. If you share a changed version, please give it a different name, icon, and app ID (`applicationId`), so people can tell it apart from the official app and don't bring its problems here.

### Third-party code

Scaffandor includes code from other projects, which stays under its own license:

| Component | License |
| --- | --- |
| [adblock-rust](https://github.com/brave/adblock-rust) (Brave) | Mozilla Public License 2.0 |
| [jni](https://github.com/jni-rs/jni-rs), [serde_json](https://github.com/serde-rs/json) | MIT or Apache License 2.0 |
| AndroidX, Material Components, Room | Apache License 2.0 |
| [OkHttp](https://github.com/square/okhttp) | Apache License 2.0 |
| Kotlin and kotlinx.coroutines | Apache License 2.0 |

The app lists these in **Settings → About Scaffandor & Licenses**. Filter lists and the ad blocker's helper scripts are downloaded from their publishers at run time and are not part of Scaffandor; each comes under its publisher's own license.
