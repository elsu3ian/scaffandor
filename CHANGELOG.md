# Scaffandor Changelog

What changed in each version of Scaffandor, which was called Scraffold up to 1.1.0-beta.

---

## [1.3.0] - 2026-12-26

### Added
- **Skip parts of YouTube videos**: Skips sponsors, intros, reminders to subscribe, the parts of music videos that aren't music, and more, as marked by viewers on SponsorBlock. Pick what to skip in the YouTube app's settings, under Skip parts of videos. It's off until you do, and every skip can be undone.
- **App-like YouTube**: Videos slide up over the page you're on. Swipe one down, or press back, and it shrinks to a small player that keeps playing while you browse; swipe it down again to close it. Turn the phone and the video fills the screen. It also hides the buttons and popups for YouTube's own app, stops taps from flashing or selecting text, and starts videos at the quality you choose. Turn it on in the YouTube app's settings.
- **The bottom bar on Shorts**: With App-like YouTube on, it stays there too, and the video ends above it, so less of its sides is cut off.
- **Save next to a Short**: A button beside the video, in place of looking for it in the menu.
- **Bookmarks**: Tap the star in the browser's menu to keep a page. Bookmarks have their own page with a search box, show up as you type an address, and are part of your backup.
- **Shortcuts on the browser's start page**: The sites you use most, a search box and your latest pages. Hold a shortcut to remove it. Incognito tabs get a start page of their own that doesn't show your history.
- **Pick your search engine**: Google, DuckDuckGo, Brave Search, Bing, Startpage or Ecosia, from the browser's menu.
- **Search suggestions as you type**: Off until you turn them on, because they send what you type to your search engine. Addresses and incognito tabs are left out.
- **Camera, microphone and location in the browser**: Sites can now ask, and you choose each time. Before, they were always refused.
- **Open links from other apps**: Pick Scaffandor as your browser and links open in a new tab. Pressing back returns you to the app you came from.

### Changed
- **An app's settings save by themselves**: Each switch counts the moment you flip it, and there's no Save button to forget. A new name or address is saved when you leave its field.
- **Less data when you leave YouTube**: With the screen off or another app open, only the sound matters, so the picture is loaded at its smallest size. Your quality comes back when you do, and the sound stays as good as it was.
- **Icons, Grid and List moved into Customize**: The tabs are gone from the shelf, so your categories have the row to themselves. Scaffandor now remembers the view you pick.
- **A new address bar**: It shows the site you're on, and the whole address when you tap it. It suggests pages from your history and bookmarks as you type, has a button to clear it, and reload turns into stop while a page loads. The bar slides away as you scroll down and comes back as you scroll up.
- **A new tab list**: Tabs are cards with a picture of the page. Swipe one away to close it, with an undo, and find incognito tabs on a side of their own.
- **New browser menus**: The menu has icons, with back, forward, bookmark, share and reload along the top. Holding a link or picture now also lets you open it in an incognito tab, share it, or copy a picture's address.
- **History by day**: Browser history is grouped by day, and you can search it.
- **Pages opened from a link in an app** have a menu too, with find in page, desktop site, share and copy link.
- **Backups under the app's own name**: Backup files now say Scaffandor inside. Ones you made before still open.

### Fixed
- **Crash when leaving some sites**: Sites that keep a lot of data in their page history could close the whole app, and stop its sound, the moment you left it or turned off the screen.
- The three dots next to an app work in the list you open by holding the ball, and each app shows how much was blocked in it.
- The shield's count for a site was too low, because it started over just as the page opened.
- Pasting a full address after the https:// already in the address box no longer adds the app with a broken address.
- **Sound that stopped with the screen off**: YouTube muted the next video in a list when it started by itself, the phone could fall asleep between two parts of a video, and a page that was slow to answer was closed. Play on the notification now also works after a long pause.
- **The screen turns off by itself again**: It stayed on when a site asked for that, when a silent video played by itself, and on every page after a video. Now only a video you're watching or a file being saved keeps it on.
- **Less battery use**: Previews no longer play behind an open YouTube video, a closed small player goes to sleep, and the shelf doesn't measure the cache every time you return.
- **Clear messages when a page doesn't open**: The browser says whether you're offline, the address is wrong, the site is down or it isn't safe, with a button to try again.
- Holding a link in an incognito tab and downloading it no longer uses your normal logins.

---

## [1.2.1] - 2026-12-24

> **Coming from 1.2.0-beta or older?** This version has a new app ID, so Android installs it next to the old Scaffandor instead of over it. Back up your apps in the old one's Settings, install this version, restore the backup in it, then uninstall the old one. You'll need to sign in to your sites again, and set up app locks, categories, dark mode, custom CSS and extra domains again. This happens only once.

### Changed
- **Out of beta**: Scaffandor no longer calls itself a beta. Settings and About show the version number instead.
- **New app ID**: Sites that refused Scaffandor by its old ID can open again.

### Fixed
- **Ads in YouTube videos**: Ads came back after Android closed Scaffandor in the background and you opened it again, and stayed until you reloaded the page. The same could happen right after turning ad blocking on, or when an app opened before the block lists were ready.
- If the ad blocker's scripts fail to download, Scaffandor tries again after 15 minutes instead of 6 hours.
- **Update notices show up sooner**: Scaffandor looks for a new version each time you open it or come back to it. Before, it looked only once every 12 hours, and a look without internet used up that turn. Closing the notice keeps that version quiet for 12 hours.
- The notes in an update notice no longer start with a stray ">".

---

## [1.2.0-beta] - 2026-12-24

### Added
- **App lock**: Ask for your fingerprint, face or screen lock before Scaffandor opens, or only for the apps you choose. It can lock again as soon as you leave, or after 1, 5 or 15 minutes. Locked screens can also be hidden in Recents, which blocks screenshots of them too. Find it in Settings, and in each app's settings under Require unlock.
- **Incognito tabs**: Open one from the browser menu or the tab list. Pages you visit there stay out of your history, and their cookies and data are erased when you close the last incognito tab. This needs a recent Android System WebView; on an older one, incognito tabs only stay out of your history.
- **Picture-in-Picture**: Leave an app while its video is fullscreen and the video carries on in a small window.
- **Notifications from sites**: While a web app is running, its notifications arrive as normal Android ones.
- **Categories**: Sort your apps into groups such as Social or Work, and show one group at a time on the shelf.
- **Home screen shortcuts**: Hold an app on the shelf to put it on your home screen by itself.
- **Share links to Scaffandor**: Share a link from any app, then open it in the browser or add it to your shelf.
- **Find in page**: Search for words on the page, in your apps and in the browser.
- **Force dark mode and custom CSS**: Darken a site that has no dark theme, or change how it looks with your own CSS, one app at a time.
- **Allowed extra domains**: List other sites, such as a sign-in page, that should open inside an app instead of in the browser on top.
- **Change an app's address and icon**: Both can now be edited in the app's settings, and the icon can be put back to the site's own.
- **Open blocked sites in another browser**: When Cloudflare refuses to show a site inside an app, Scaffandor offers to open it in Chrome, Brave or Microsoft Edge. You can set an app to always open that way, and pick the browser in Settings.
- **Keyboard shortcuts**: With a keyboard connected, Ctrl+R or F5 reloads, Ctrl+F finds in the page, and Alt with the left or right arrow goes back or forward. In the browser, Ctrl+T opens a tab and Ctrl+L goes to the address bar.
- **Script console**: See what your userscripts log and which errors they hit, from the page's userscript menu.
- **More userscripts and web apps work**: Scripts can use more of Tampermonkey's functions, and sites that need shared workers, such as some Matrix chat apps, can now run.

### Changed
- **New name**: Scraffold is now Scaffandor. It's the same app, so it updates over Scraffold and keeps your apps, logins and settings. Backups made in Scraffold still restore.
- **New logo**: A sharp S with a green lightning bolt, on the app icon, the About screen and notifications from sites. The icon can follow your phone's theme colors on Android 13 and newer.
- **Closing an app really closes it**: Swipe an app away in Recents and it opens on its first page next time, like any other Android app. If you only leave it, your page is still there when you come back.
- **Cookies from other sites are now accepted unless you turn them off**: Many sign-in pages and embedded players need them. To block them, turn off Accept cookies from other sites in Settings or in an app's own settings. The browser always accepts them.
- **Fewer switches to the mobile version**: In desktop mode, Scaffandor now lets Cloudflare's check do its work first. It only offers the mobile version once the check has come back three times within two minutes.
- **Backups hold more**: Your own filters, the sites where you turned blocking off, separate logins and your choice of browser for blocked sites are now saved too. Older backups still restore.
- **Safer script updates**: Script updates only download over a secure connection, and one that wants more access asks you first.
- **Less battery and storage**: Pages do less work in the background. The ad blocker's files are compressed, and temporary files clear themselves at 300 MB instead of 500 MB.

### Fixed
- Playback pauses when you unplug your headphones or they disconnect.
- You can pick several files at once when a site lets you upload more than one, and uploads also work in the browser that opens on top of an app.
- Your apps list and browser history are no longer included in Android's own cloud backup or copied to a new phone. Use Scaffandor's backup file to move them.
- Sites can no longer use special links to make the browser open unsafe addresses.
- Going to a new address while a browser tab is still starting no longer opens the tab's old page instead.

---

## [1.1.0-beta] - 2026-11-04

> **Coming from 1.0.3-beta or older?** Those builds were signed with a temporary key, so this one can't install over them. Back up your apps in Settings, uninstall Scraffold, install this version, then restore the backup. You'll need to sign in to your sites again. This happens only once: from now on, every update installs over the last.

### Added
- **A Downloads page**: Open it from the browser menu, or from the button that shows when a download starts. It lists everything you downloaded in your apps and the browser, newest first and by day, with each file's size and site, a picture of photos and videos, and how much room downloads take. Filter by videos, images, audio or PDFs, or search by name. A file still coming in shows how far along it is, and can be cancelled. Tap a file to open it, or use its menu to share it, copy its link or delete it. A download that failed can be tried again, signed in the same way as the app it came from.
- **Download images and links**: Hold an image or a link in the browser to download it, like in Chrome.
- **A guide for your first visit**: The first time you open Scraffold, a short guide shows you where everything is, with a demo app on the step about your apps if your shelf is still empty. You can watch it again from Settings, under How to use Scraffold.
- **Usage, with Screen time and Battery pages**: See how long you spent in each app and the browser, and how much battery went while each was open, in Settings. A ring shows each app's share with the total in the middle, and a dropdown lets you look at a day hour by hour, or the last week, 14 days, month or year. Tap a bar to see just that hour, day or month. Battery use is an estimate, since the screen and apps in the background count too, so the Battery page also opens your phone's own battery usage. Only the numbers are kept, on your phone: each day for a year, and hour by hour for a month.
- **A proper media notification**: When a video or song keeps playing after you leave an app, the notification shows what's playing, who made it and which app it's in, with its cover and a seek bar. Sites with playlists get previous and next buttons, and anything else gets buttons that jump 10 seconds back or on. Pages without a cover get one in your accent color, and your phone colors the player to match.
- **Refresh rate**: Some phones keep apps they don't know at 60 Hz. Settings now lets Scraffold ask for 60, 90 or 120 Hz, or Adaptive, which runs at the fastest rate while you touch or scroll and slows down once the screen is still. Rates your screen can't do are greyed out, and Phone default stays the battery-friendly choice. Settings shows the rate the screen runs at right now. Some phones, Xiaomi's among them, pick the rate themselves whatever an app asks; Scraffold checks for that once and leaves the choice to the phone there.
- **Cloudflare in desktop mode**: the check still never accepts desktop mode, because Android's WebView names the app in a header on every request and an app can't take it off. When it turns up, Scraffold now offers the site's mobile version instead, which the check accepts, still zoomed out to a desktop's width. Tick "Don't ask again" to have it switch by itself or never ask. Settings, Cloudflare checks in desktop mode, changes the answer or forgets the sites.
- **Clear cache and Clear data for each app**: Hold an app on the shelf to clear its cache, or its data, which signs it out and erases what its site saved, like a phone does for a real app. It stays on your shelf with its settings, and your other apps stay signed in.
- **Bring back what you hid**: The shield now shows how many things you hid on the site you're on, and one tap shows them again. You can also remove them one by one in Settings, under Ad blocking, My filters.
- **Back and forward buttons in the browser**, next to the address bar, like a regular browser.
- **The side ball goes either side**: Drag it to the left or right edge of the screen and it stays there.
- **Update notices**: When a new version is out, the home screen tells you what's new and can install it for you. You can also check from About.
- **Apps that look like the real thing**: When you add a site, Scraffold uses the site's own app name, icon and colors, and opens it on the right page. Links to other sites open in a browser on top, so the app stays put.
- **Pull to reload**: Pull down at the top of a page to reload it. Pages that scroll inside themselves, like feeds and chats, just scroll. You can turn this off in Settings.
- **See what was blocked**: The shield button on the side ball shows how many ads, trackers and pop-ups were stopped on the site you're on.
- **Hide anything yourself**: Tap Hide an element in the shield, then tap the ad or box you want gone. Scraffold remembers it for that site.
- **Turn blocking off for one site**: If a site breaks, switch blocking off just for that site from the shield.
- **Your own filters**: Ad blocking settings has a place for your own block rules, if you know how to write them.

### Changed
- **Ad blocking is off until you turn it on**: Turn it on in Settings, under Ad blocking, after reading what it does. Once on, it blocks far more than before, including ads inside videos on many sites, and it catches ads as the page opens instead of after. The ad blocking window shows how many block lists and rules are in use.
- **Sign in once**: All your apps and the browser now share your sign-ins, so signing in to Google once works everywhere. If you want a second account in one app, turn on Separate login in that app's settings.
- **Fewer pop-ups**: Windows a site opens on its own are held back with a notice, so you choose whether to open them. Sign-in windows still open straight away.
- **Sites treat Scraffold like Chrome**: Fewer sites refuse to work or ask you to switch browsers. Pages no longer see the parts of the browser Scraffold changes to keep media playing in the background, and they find a `window.chrome` as they would in Chrome, both of which bot checks look for.
- **A permanent signing key**: Updates now install over the version you have, from this one on.
- **A black background to start**: The Cosmic background is now a style you turn on in the theme settings.
- **A tidier home screen**: Your apps scroll under a frosted top bar, and the Icons, Grid and List tabs scroll away with them.
- **Clearer words**: Settings, About and the other screens now say what things do in plain language.

### Fixed
- The home screen folder no longer shows its apps on top of its title when they don't all fit.
- Settings, app settings and About now scroll all the way to the bottom.
- Scrollbars run along the screen's edge instead of over the cards.
- Desktop mode now names your phone's own processor and says Linux, matching what the page itself sees.
- Pop-up windows, like the one when importing a backup, now match your theme.
- After importing a backup, its theme and Cosmic background show straight away.
- Removing a filter under My filters takes effect when you reload the page, and tapping outside the window no longer throws away what you typed.
- Turning ad blocking on or off now reaches a browser that was already open.
- Security check pages no longer fill up your browser history.
- **Downloads a page puts together itself now save**: Some sites build a file in the page, like a video joined from its stream, then hand it over to save. Scraffold used to say these "can't be saved directly". They now go to Downloads with the name the site gave them, in your apps and in the browser. Sites that write a file as it comes in, the way desktop Chrome lets them, write it straight to Downloads, so a long video no longer has to fit in the page's own storage first, and the screen stays on until it's done.
- **Downloads from sites that check where you came from**: Downloads now tell the site which page they started on, as browsers do, so sites that only hand files to their own pages let them through.
- **A file's address typed into the browser downloads once**: The tab stays on the page you were on, instead of downloading the file again each time the browser opens.
- **Downloads on Android 9 and older**: Scraffold now asks for storage access the first time it saves a file, instead of failing to start the download.

---

## [1.0.3-beta] - 2026-11-02

### Added
- **Edge to edge**: Apps fill the whole screen, around the camera cutout too.
- **Links open where they should**: Links to other apps, like Discord and Telegram, open in those apps.
- **The side ball**: A small ball at the edge of the screen gives you reload, home and ad blocking in one tap. Hold it to switch between open apps, and drag it anywhere.
- **New sheets for adding apps, themes and default settings.**
- **Home screen folder**: A widget with three of your apps up front and a folder with all of them.
- **Quick Browser**: Browse any site, with tabs and history, and add any page to your shelf.
- **Background play**: Music and videos keep playing after you leave an app, with controls on the lock screen.
- **Ad blocking**: Uses the same public block lists as popular ad blockers, kept up to date by themselves.
- **Sorting**: Sort your apps, or drag them into your own order.
- **Page and text size**: Set for each app, or for the browser.

### Changed
- Each app opens where you left it, and shows up on its own in Recent apps.
- About shows that this is a beta, and the update check finds beta versions.
- Scraffold is now free for personal, noncommercial use.

### Fixed
- Apps left open when the phone restarted could come back as the wrong site.

---

## [1.0.2] - 2026-11-02

### Added
- **A fuller script editor**, with menus, line numbers and a settings tab for each userscript.
- **More in About**: What's inside Scraffold, and the licenses of what it's built on.
- **More settings**: Default settings for new apps, and switches for gestures, the loading bar and clearing temporary files.
- **Home screen polish**: A clearer tab underline, a theme button, and a bar showing how much was blocked.

---

## [1.0.1] - 2026-11-02

### Added
- The status bar no longer covers the top of any screen.
- **Userscripts**: A screen to add, turn on and off, and manage userscripts.
- **New script template** to start a userscript from.
- **Ad blocking panel** in Settings, with how much was blocked.
- **App options**: Hold an app, or tap its menu, to open it, go fullscreen, manage its scripts or remove it.
- **Empty shelf message** that tells you how to add your first app.
- **Icons, Grid and List views**, with a colorful placeholder icon for each app.
- A small notice when an app runs your userscripts.

### Changed
- New looks for the Icons, Grid and List views.
- More settings, including gestures, storage, and backing up and restoring your apps.
- A neater + button.

### Removed
- Scraffold no longer adds sample apps. Your shelf starts empty.

---

## [1.0.0] - 2026-11-02

### First release
- Turn any website into an app on your phone.
- Your apps, scripts and settings are saved on the phone.
- Built-in ad blocking.
- Userscripts that run as a page loads.
- Swipe with four fingers to reload, and temporary files clear themselves at 500 MB.
- A dark look.
