# bluedotOFF

**English** | [한국어](README.ko.md)

**[⬇ Download the latest APK](https://github.com/mattewbel/bluedotOFF/releases/latest)** — under **Assets**, choose the file ending in `-release.apk`.

> 🔒 **[Source available](LICENSE) · No ads, analytics or tracking · No root**  
> The wireless debugging connection stays inside the phone (127.0.0.1). Location permissions are untouched; only one indicator flag (`0x100`) changes.  
> To confirm a download is the official file, compare its SHA-256 with the value in the file ending in `-checksums.txt` under **Assets**. Signing certificate SHA-256: `61:9F:E1:EC:BD:F5:9D:5D:0B:83:8D:DC:64:20:E5:8B:E9:0F:82:8B:E1:1C:B6:1F:E6:C8:E6:AA:4C:EA:AD:62`

An app for Samsung One UI 9 (Android 17) phones that **hides the blue location indicator (Blue Dot) only for the apps you choose**.
Location permissions and location history stay as they are. bluedotOFF changes a single setting that controls the status bar indicator, and it records the previous state so you can undo it in the app.

- On Wi-Fi, you can set up bluedotOFF on your phone using **Wireless debugging**. Without Wi-Fi, you can [start it from a PC over USB](#no-wi-fi-start-from-a-pc). If you already use Shizuku, you can [connect through Shizuku](#already-use-shizuku-connect-through-shizuku) instead. None of these requires root or an unlocked bootloader.
- No ads, no analytics, no tracking. The internet is used only if you turn on the optional [update check](#update-check) (off by default), to check GitHub for a new version. Your browser and email app may use the internet separately when you open them.

> **Note:** bluedotOFF is a personal project and is not affiliated with Samsung or Google. It uses Developer options and a debugging connection; use it at your own risk. You can restore the original state from the app, but **restore everything before uninstalling the app**.

## What it does

<p align="center"><img src="docs/screenshots/promo-en.gif" width="100%" alt="bluedotOFF overview: the blue location dot, hiding it only for apps you choose, background watch"></p>

<p align="center"><img src="docs/screenshots/before-after-en.png" width="640" alt="Before: a blue location dot appears in the status bar. After: it does not."></p>

| Home | Add apps | Settings |
|:---:|:---:|:---:|
| <img src="docs/screenshots/en/home.png" width="240" alt="Home screen"> | <img src="docs/screenshots/en/add-apps.png" width="240" alt="Add apps screen"> | <img src="docs/screenshots/en/settings.png" width="240" alt="Settings screen"> |
| Applied apps and apps to reapply at a glance | Pick apps to hide and apply at once | Scope, automatic management, background watch, reapply notifications, apps left hidden |

<p align="center"><img src="docs/screenshots/en/widget.png" width="360" alt="Home screen widget: 213 apps kept hidden, watching, with a refresh button"><br><sub>Home screen widget</sub></p>

<sub>These screenshots show an earlier version on a Galaxy Z Fold7. App names and icons are blurred. The app follows the phone’s language and falls back to English.</sub>

1. On Wi-Fi, pair bluedotOFF with your phone using Wireless debugging. Without Wi-Fi, follow [Start from a PC](#no-wi-fi-start-from-a-pc).
2. Choose the apps whose blue location dot you want to hide.
3. When those apps use location, the blue dot no longer appears. Location features and permissions keep working.

## Why

Starting with One UI 9, a blue dot appears in the status bar whenever an app uses location. That is good for privacy, but it also keeps showing for apps you **already trust**, such as weather or maps. Turning off their location permission breaks them.

bluedotOFF has one goal:

- **Turn off the dot only for apps you trust.** Location permissions, history and other apps are left alone.
- **Touch the phone as little as possible.** No root and no system file changes; one setting per app.
- **Reversible.** The previous state is recorded first, and nothing is changed when the state cannot be confirmed. If the record or an app's install details cannot be confirmed, restoring also stops and tells you why.

## Limitations

- **Only apps allowed “Precise” location can be hidden.** Apps allowed only approximate location cannot.
- **The blue dot can come back.** A phone restart, an app update, or a change in the app’s own settings can bring it back. A running [background watch](#background-watch) can hide it again. Otherwise, bluedotOFF can do this when you open it if **Reapply automatically when opened** is on and the connection is ready.
- **Developer options are required.** The app uses Wireless debugging (Wi-Fi); without Wi-Fi you can [start from a PC](#no-wi-fi-start-from-a-pc). Some banking and payment apps, common in Korea, refuse to run while Developer options or USB debugging are on, so you may have to turn them off briefly for such an app.
- **Auto Blocker can stay on between checks.** If you use “Only when you open the app”, you can leave USB debugging off and turn Auto Blocker back on after applying. Apps normally keep their last applied setting. When you want to check, reapply, or restore, temporarily turn off Auto Blocker in Settings → Security and privacy. You can turn it back on when you finish. Background watch requires USB debugging to stay on. If enabling Auto Blocker turns USB debugging off, the watch stops.
- **For Galaxy phones on One UI 9.** The developer verified the Galaxy Z Fold7; other models are confirmed by user reports ([Tested devices](#tested-devices)). US models have been reported working too. On an unconfirmed model or after a system update the app shows a notice, and if the parts of Android it uses have changed, it stops without changing anything.
- **Restore everything before uninstalling.** Tap Settings → **Restore before uninstalling** first. If you just uninstall, the hidden apps may stay hidden.


## Tested devices

| Device | Model | One UI | Region | Connects | Blue dot hidden | Restore | Background watch |
|---|---|---|---|---|---|---|---|
| Galaxy Z Fold7 | SM-F966N | 9 | Korea | ✅ Developer | ✅ Developer | ✅ Developer | ✅ Developer (daily use) |
| Galaxy Z Fold8 | SM-F971N | 9.0 | Korea (KOO) | ✅ User report | ✅ User report (KakaoMap, Naver Map) | ✅ User report | Not reported |
| Galaxy A24 4G | SM-A245F | 9.0 | New Zealand (XNZ) | ✅ [User report](https://github.com/mattewbel/bluedotOFF/issues/12) (Shizuku, v1.3.6) | ✅ User report (NetMonster) | Not reported | Not reported |
| Galaxy S24+ | SM-S926B | 9.0 | Europe (Germany) | ✅ User diagnostics | Not reported | Not reported | ✅ User diagnostics |
| Galaxy S25 | Not reported | Not reported | US | ✅ User report | ✅ User report | Not reported | Not reported |
| Galaxy S25 Ultra | SM-S938Z | 9.0 | Japan | ✅ User report | ✅ User report | Not reported | Not reported |
| Galaxy S25 Ultra | SM-S938B | 9.0 | Europe (Netherlands) | ✅ User diagnostics | Not reported | Not reported | ✅ User diagnostics |
| Galaxy S26 | SC-51G | 9.0 | Japan | ✅ [User report](https://github.com/mattewbel/bluedotOFF/issues/2) | ✅ User report | Not reported | ✅ User report |
| Galaxy Z Flip6 | Not reported | Not reported | Europe (reporter's location) | ✅ [User report](https://github.com/mattewbel/bluedotOFF/issues/3) | ✅ User report | Not reported | Not reported |

The Fold7 was tested on firmware F966NKSUCCZIH. On newer firmware, you can use bluedotOFF if its compatibility checks pass. If Home shows an **Unverified system notice**, tap **Got it** to dismiss it for that system version. Compatibility checks still apply.

Tried a different model? You can email us from Settings → About & support → **Copy and send diagnostic info**, or share your results in [Issues](../../issues). The button opens an email for you to review and send. It’s also on the setup screen if your phone is unsupported or hasn’t connected yet. GitHub issues are public. Reports of working devices are welcome too.

## Updating to 2.0.0

The installed app is now called **bluedotOFF**. Earlier builds displayed **bluedotOFF Safety**. The package and signing certificate stay the same.

**Preview your home theme.** Tap **Explore themes** on Home or find **Home theme** below Language in Settings. Compare Classic, Status, Sunlit Sea and Cat before and after adding example apps. Only **Apply theme** saves your choice. Cancel keeps your existing theme. If you have already chosen a theme, use Settings to change it.

Sunlit Sea extends the sky across the top of Home. Cat shows up to three recent location records. In Status, Sunlit Sea and Cat, routine connection help appears below the summary. Issues with restore records or background watch still appear first.

If the last check confirmed that all registered apps were hidden and nothing needs attention, Sunlit Sea keeps a faint sun and reflections while disconnected. “All dots hidden” means all registered apps were verified this visit. “All were hidden last time” describes a previous result while a complete current check is unavailable. Reconnect to check the current status. With large text in Cat, the artwork makes room for the connection button when the update notice is visible.

In Status, Sunlit Sea and Cat, tap the registered apps heading to collapse or expand the list. Apps needing attention stay visible. Sunlit Sea also offers grid and list views. Find **Blue dot appeared** and **Last night's log** in the **⋮** menu in History.

The app icon automatically wears a Santa hat on December 25 in your local time zone and returns to normal on December 26, even if you turned the feature off in an earlier build. Power saving or your launcher may delay the change. A home screen shortcut may move.

**Install the APK over your existing app.** Version 2.0.0 continues to use your 1.4.0 restore records and watch preferences. When you request a restore for several apps, bluedotOFF records the request together and verifies each result separately. Some apps may still need a manual check.

- In **History → ⋮ → Blue dot appeared**, pick an app to see its last check and recent reapply event. You can tell when opening bluedotOFF hid the dot again. The log cannot tell which app caused a visible dot or how long it stayed on screen.
- **History → ⋮ → Last night's log** summarizes retained connections and automatic reapplications from 10 pm yesterday to 7 am today. A gap in the log tells you nothing about continuous coverage.
- **Review previous task** appears on Home when manual work is unfinished. Tap an app to check its current state. Clearing this reminder leaves your settings and restore records intact.
- In **Settings → Transfer selection list**, save your choices to a file. Set up the connection on the new phone, open the file, then select and confirm the apps to apply. The app checks installed signatures and current settings. Shared groups, existing records and apps whose indicator is already off are skipped. Original settings, permissions and watch consent stay on the old phone.

When reboot and update work overlap, the app checks for a valid pending request. Turning the watch off and back on invalidates canceled requests. Starting a new helper in direct mode requires Wi-Fi. System scheduling and existing start limits can delay recovery.

## Changes in 1.4.0

**Open the APK to update your existing installation.** Uninstalling or clearing app data deletes your restore records. The first successful read converts existing records to a new format. Version 1.3.6 and earlier can’t read that format.

- Tap **View settings summary** below **App updated** on Home to see your saved app count, reapply-on-open preference and background watch setting. **Got it** or **×** dismisses this update notice. Back or a swipe down closes just the summary. Open **Settings → Version** to see the summary again, including on small screens or when an urgent action takes priority.
- With direct connection, automatic wireless debugging management and reapply on open enabled, bluedotOFF checks registered apps when Wi-Fi returns or switches to a different network while the app is open. It checks for an actual Wi-Fi connection even when a VPN is active. It can check again if the connection takes time to settle or changes during the check. After reapplying to some apps, it reports a current all-hidden result only when the rest are verified too. With background watch off, if one indicator switches back on during verification after Wi-Fi reconnects, the app can check and reapply that target once more. Leaving the app or changing permissions or restore records cancels that extra attempt. With direct automatic management and reapply on open enabled, Home can recheck a registered app when Android reports a late change, even with background watch off. It only reapplies a confirmed return after safety checks and stops this extra work when you leave Home.
- Tap **Reapply** next to **Apps to reapply** to choose several apps at once. Give checks in progress time to finish. If an app needs attention, tap **See why**.
- [Background watch](#background-watch) checks sooner when the dot returns. After a restart, interrupted checks can continue with the remaining apps when it’s safe to proceed.

## Install

Open the [latest release](https://github.com/mattewbel/bluedotOFF/releases/latest). Under **Assets**, download the file ending in `-release.apk` and open it to install. You may need to allow "Install unknown apps" the first time.

To get new versions without checking GitHub yourself, add `https://github.com/mattewbel/bluedotOFF` to [Obtainium](https://github.com/ImranR98/Obtainium), an open-source app that installs updates from GitHub releases. It installs the same signed APK, and Android refuses an update signed by anyone else.

## Requirements

- A phone with Samsung One UI 9 or later and Android 17 or later
- Wi-Fi connection (needed for Wireless debugging; no data is sent over the internet. With background watch it is needed only to start the watch.) No Wi-Fi at all? [Start from a PC](#no-wi-fi-start-from-a-pc) instead. The optional [update check](#update-check) is the only internet use.
- Apps to hide must have location allowed as “Precise”.
- On first connection, the app checks the parts of Android it uses. Confirmed models are listed in [Tested devices](#tested-devices). Other One UI 9 models run with an **Unverified system notice** as long as those parts keep the same form; if they changed, the app stops without changing anything.

## First-time setup

Tap **Start with Wi-Fi** and the app guides you step by step. Completed steps are skipped automatically. The progress bar groups these steps into connection, management and app selection. Tap the progress bar to see the detailed checklist.

1. **Start with Wi-Fi**
2. Choose whether to allow notifications (you can enter the pairing code from a notification)
3. Enable Developer options — About phone → Software information → tap **Build number** seven times (with notifications allowed, a notification at the top says what to tap)
4. Connect to Wi-Fi (no Wi-Fi? tap **No Wi-Fi? Start from a PC** below the button; see [Start from a PC](#no-wi-fi-start-from-a-pc)). To use an installed copy of Shizuku instead, select **Other ways to connect** on the first screen (see [Connect through Shizuku](#already-use-shizuku-connect-through-shizuku)); choosing Shizuku skips steps 5–7 and 9
5. Allow Nearby devices
6. Turn on Wireless debugging → tap **Pair device with pairing code**
7. Enter the six-digit code using **Enter code** in the notification (without notifications, use split screen and enter it in the app)
8. Check the device and apps
9. Choose how to manage the dot. **Automatic background watch** uses USB debugging. Read the five-second warning and open Developer options if USB debugging is off. **Only when you open the app** uses wireless debugging when needed. **Manage manually** leaves automatic management off.

The remaining steps depend on your choice:

- **USB watch:** step 10 **Disable battery optimization** (optional; **Not now** skips it) → step 11 scope → step 12 final device check → Home.
- **Only when you open the app or Manage manually:** step 10 scope → step 11 final device check → Home.

Battery settings change only when you approve Android’s confirmation dialog. The tested Fold7 shows **OK / Cancel** (in the system language). After cancelling, tap **Not now** in the app to continue. If the dialog cannot open or the exemption is already allowed, the app opens App info → Battery → **Unrestricted** instead.

You usually only need to pair once. Pair again if the phone forgets the connection or the pairing expires.

## Using the app

- **Refresh history:** Pull the list down or tap ↻. **Reapply history** shows the latest results and times, including background watch, reapplying on app open, and manual reapplying. It keeps the latest 200 records. This tab works without Wi-Fi or a debugging connection.
- **Hide:** Home → **Add apps** → find apps with search and filters → **Add N**. On first use or when resuming a selection, check the list before confirming. For an app whose hidden state has been verified, its detail screen shows no apply button. You can also hide apps that recently used location from **History**. Tap an app in History to see its details, and tap ↻ to reload the history.
- **Restore:** Home → **Restore apps** → **Restore all**, or **Choose apps** (also Home → **Edit**) to pick apps with search and Select all like Add apps, then **Restore N**. You can also restore one app from its detail screen with **Restore original display setting**.
- **Reapply:** On Home, tap **Reapply** or **Check and reapply**. The app compares the current state with saved records; choose eligible apps and review the changes. If a selected app has a pending restore request, explicitly agree to cancel that request and hide it again before starting. Apps that cannot be safely checked remain unchanged and show a reason. For automatic recovery after a restart, see [Background watch](#background-watch).
- **Temporary read failures:** An incomplete current-state read can be checked up to three more times, after waits of 5, 15 and 30 seconds. Home shows progress while waiting. Connection errors and damaged records are excluded from these retries; apps whose status remains uncertain are left for checking.
- **Check again:** Tap ↻ next to **Last checked N min ago** on Home to recheck your registered apps right away.
- **Widget:** Long-press the home screen and choose **Widgets → bluedotOFF**. The widget follows your chosen Home theme. Tap the **refresh icon** on the right to check your registered apps and reapply hiding where needed. The widget uses background watch when it’s running. With the watch switched off and [automatic management](#manage-wireless-debugging-automatically) enabled, it connects over Wi-Fi. After a successful reapply, the widget briefly shows how many apps it re-hid, then returns to the current status. Tap the widget itself to review any apps that still need attention. With the watch off and refresh available, the widget shows the last result or prompts you to refresh if there is no check yet. If Android blocks the start, you’ll see a brief message.
- **Buy Peek a coffee** is near the bottom of Settings. The five-second silent scene plays locally. If animations are off, you’ll see a still image. Tap **Support on Ko-fi** to open the [official support page](https://ko-fi.com/bluedotoff) in your browser. For a single tip, select **One time**. Support is optional. All features and themes remain free.
- **Supporter credits** are optional. Tap **Write request email** and send the draft from the address you used on Ko-fi. Enter only a public nickname and review the consent text before sending. The developer checks the sender address against the support record. No diagnostics are attached and no receipt is needed. Only after both completed support and consent are confirmed will the next GitHub release post list your nickname once as a supporter under **Thanks to**. The post remains public. To cancel, email from the same address before publication.
- **Shortcuts:** Long-press the bluedotOFF icon for **View history** and **Add apps**.
- **Before uninstalling:** Settings → **Restore before uninstalling**. It returns every hidden app to its original state (and turns off background watch and automatic wireless debugging management) and then tells you whether you can uninstall bluedotOFF. A confirmation waits five seconds before you can start. Once all registered apps are restored, the app also turns USB and wireless debugging off if it has the required settings permission; otherwise, turn them off in Developer options.
- **Keep the screen open while it works.** If you leave the app during apply or restore, the remaining apps are not changed. Apps already done stay as they are.
- **Apps left hidden (only after a reinstall):** Only needed if bluedotOFF was removed and installed again. Settings → **Apps left hidden (only after a reinstall)** → pick apps → **Unhide N**. Preinstalled apps may have had the indicator off originally, so Select all skips them; pick them one by one.

### If your restore records need attention

The app can repair a damaged record from a verified, up-to-date copy. If verification fails, changes pause. Tap **Check records again** on Home. The current indicator alone can’t establish its original setting.

- If a previous restore was unconfirmed, open the app’s details and try **Restore original display setting**. The app proceeds only after checking the installation, permissions, device and other recorded conditions. An indicator that was originally off stays off.
- **Exclude from management** stops management and repeated reminders. Permissions, the original record and any protective lock stay in place. Apps that share a setting are handled together. You can resume management in **Settings → Excluded apps**. Check excluded apps before uninstalling.

### Scope

| Scope | Included apps |
|---|---|
| Regular apps | Regular apps that have their own location setting (including preinstalled apps that pass the checks) |
| Include system apps | Regular apps plus app groups that share a location setting with other apps, system apps, apps without a home screen icon |

- Apps that share a setting with other apps are hidden and restored together as a group. Large groups (10 or more apps) and Android system groups (e.g. Find My Mobile) ask once more before they are selected. Groups in which no app uses location are not listed.
- Lowering the scope first restores the apps that fall outside the new scope, then changes the scope.

### Manage wireless debugging automatically

When on, the app keeps Wireless debugging on only while you use it and turns it off shortly after you leave the app (if the app is force-closed before that, it turns it off the next time you open the app). For this, the app is given permission to change system settings once. The permission is used only to turn Wireless debugging on and off, to keep pairings from expiring after 7 days, and, after **Restore before uninstalling** has restored every app, to turn USB and Wireless debugging off. To do that it turns off Android’s 7-day expiry for debugging authorizations, so computers this phone has allowed to debug it do not expire either. Turning automatic management off or **Restore before uninstalling** puts the original value back.
To stop, turn off **Settings → Manage wireless debugging automatically** or tap **Settings → Advanced settings → Remove automatic management permission**. Without automatic management, you can turn it off yourself with **Settings → Turn off wireless debugging** after you are done.
With background watch on, this switch is locked, and wireless debugging is turned on briefly only to start the watch again after a restart or an update.

### Background watch

In Settings → **Connection** (off by default). The first time you turn it on, read the five-second warning and confirm. Choosing **Automatic background watch** in setup step 9 turns it on too. The **Disable battery optimization** switch is available to all users. Turning it off opens App info; choose Battery → **Optimized** to remove the exemption. The switch changes only after the app reads the actual setting again. Turning it on opens Android’s confirmation dialog, where you choose whether to allow it. On Samsung phones, allowing the request applies **Unrestricted** battery use. If the dialog cannot open or the exemption is already allowed, you can use Settings → App info → Battery → **Unrestricted**. This may help background watch work after you close the app, but may increase battery use and does not guarantee Android will keep the process alive. You can change the setting at any time. During first-time setup, this offer appears before scope selection only if you chose background watch; **Not now** is available.

> Direct and PC connections require USB debugging. Shizuku requires either USB debugging or wireless debugging.

- **What it does:** While USB debugging is on, apps that lost hiding (an app changed its own settings or was updated) are hidden again as soon as the change is detected, even without opening bluedotOFF. This usually takes a few seconds but can be slower, for example in power saving. Wi-Fi and wireless debugging can be off meanwhile.
- **Failed re-hides:** If re-hiding a single app that bluedotOFF hid before fails safely (nothing was changed), the watch tries again after 10 minutes, up to 3 times in 24 hours while the problem lasts. Shared app groups are not retried this way. Restoring that app cancels this.
- **What it needs:** USB debugging has to stay on. The app never turns USB debugging on for you; it opens Developer options for you. If USB debugging is off when you turn the switch on, the app explains this first, and the watch turns on only once you come back with USB debugging on.
- **After a restart or update**, check that background watch and **Reapply automatically when opened** are on. Direct connections need Wi-Fi and automatic management of wireless debugging. Shizuku needs to be running. If you started from a PC, start again from your PC. Unlock your phone once after restarting. The watch may reconnect before it finishes checking your apps.
- **If the watch stops**, the app can try to reconnect when your chosen connection is ready. After a confirmed exit, the request can wait up to 30 minutes if the USB setting cannot be read or Shizuku is off. Once the watch connects, the app asks Android to check about every 15 minutes. No extra resident app is installed.
- **If reconnection takes time**, automatic starts are limited to three per hour and six per 24 hours across all methods. Within those totals, starts without a confirmed exit are limited to one per hour and three per 24 hours. If a confirmed exit request times out or hits a start limit, the app requests one fresh check when eligible. If back-to-back updates hit a limit, the app requests another check after it expires. Android may delay or skip checks. The dot may reappear while you wait.
- If you see **“Couldn’t check the background watch connection”**, bluedotOFF is waiting to hear from the watch. The notice clears when the watch reconnects.
- **With automatic management:** While watching, wireless debugging stays off. The **Manage wireless debugging automatically** switch is locked and is used only to start the watch again.
- **Which apps:** Only registered apps that are currently applied. Restored or unregistered apps, reinstalled apps and apps that need checking are left alone. Shared groups are handled only when the whole group is registered.
- **Caution:** Some banking and payment apps may not run while USB debugging is on. Auto Blocker can turn USB debugging off, which stops the watch. Battery use may increase slightly.
- **Turning it off:** The switch in Settings stops new work at once and ends the watch after any running safety check. **Restore before uninstalling** restores through the watch connection first (no Wi-Fi needed) and then turns the watch off.
- **Recovery:** If the app cannot safely confirm a change, it stops and asks you to reconnect and check the status. Keep app data so the saved recovery record is available.
- **Safety:** No external port, root or arbitrary command execution. The watch helper accepts only fixed requests from this app (signature checked) and uses the same saved original state, fresh checks, 0/0.5/1.5-second verification and rollback. Immediate re-hiding in every sleep state is not promised.

### No Wi-Fi? Start from a PC

For phones that cannot use any Wi-Fi. Wi-Fi stays the normal way; another phone's hotspot may also work.

1. In setup step 4, tap **No Wi-Fi? Start from a PC**, read the notice and tap **Start from a PC** (starting from a PC works only as the background watch).
2. Pick **Windows** or **Mac** in the app; it then shows only the steps and command for that PC. **Send the guide to the PC** sends them by mail or a messenger, so you can copy the command on the PC.
   On the PC, open [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools), click **Download SDK Platform-Tools for Windows** (or **for Mac**), check **I have read and agree with the above terms and conditions**, download and unzip it (Windows: right-click → **Extract All**; the Mac file is `platform-tools-latest-darwin.zip`).
3. On the phone, turn on USB debugging, connect the cable and allow **Allow USB debugging?**.
4. Open a command window in the unzipped `platform-tools` folder:
   - Windows: right-click an empty spot in the folder → **Open in Terminal** (Windows 10: Shift + right-click → **Open PowerShell window here**).
   - Mac: open Terminal (Command+Space, search "Terminal"), type `cd ` (with a space), drag the `platform-tools` folder into the window and press Return.
5. Type or paste the command shown in the app and press Enter (Return on Mac):
   - Windows: `.\adb shell sh /sdcard/Android/data/app.bluedotoff/files/start.sh`
   - Mac: `./adb shell sh /sdcard/Android/data/app.bluedotoff/files/start.sh`
6. The app moves on by itself: device check, scope, final check, Home. You can unplug the cable then; keep USB debugging on.

If it doesn't work, **If the command doesn't work** in the app explains the usual messages (`adb` not found, `unauthorized`, `no devices/emulators found`, `more than one device/emulator`).

When using a PC over USB or Shizuku, you can choose whether to get an alert if background watch stops. You can continue without notifications. If the watch restarts while Home is open, bluedotOFF can check the hidden status of registered apps again.

Then you can hide and restore apps without Wi-Fi, and the watch re-hides apps as described above. After restarting the phone or updating bluedotOFF, run the command again (if you turned USB debugging off, turn it back on first); Home and a notification say so, and **How to start from a PC** shows the steps again. Automatic re-hiding after a restart is not available this way. The script only starts the app's own watch helper (no network port); the app accepts it only after the usual checks.

### Already use Shizuku? Connect through Shizuku

Optional, for people who already run [Shizuku](https://github.com/RikkaApps/Shizuku) without root. bluedotOFF does not need Shizuku.

- On the first screen, tap **Other ways to connect** to choose Shizuku if it is installed. You can switch later in Settings → **Connection method**.
- Shizuku uses the [background watch](#background-watch). Allow bluedotOFF to use Shizuku in shell mode and keep either USB or wireless debugging on. The watch stops if both are off, including when a Wi-Fi change turns wireless debugging off. We haven’t tested Shizuku with wireless debugging alone or Shizuku-Next on a physical phone with this version.
- After updating bluedotOFF, the watch can restart if Shizuku is running. After restarting your phone, start Shizuku again. You may need Wi-Fi or a PC for this step.
- If Shizuku is off, has not allowed bluedotOFF, or runs as root (not supported), bluedotOFF does not fall back to wireless debugging: Home and Settings say what Shizuku needs. To go back, Settings → **Connection method** → **Switch to direct bluedotOFF connection** (one Wi-Fi pairing).
- **Restore before uninstalling** leaves USB and wireless debugging on in Shizuku mode, because Shizuku uses them.

### Update check

Off by default. The app asks once (choose **Turn on** or **Turn off**), and you can change it any time in Settings → **Check for updates**.

- **When on:** once a day at most, the app asks GitHub for the version number of the latest bluedotOFF release. Pre-releases are ignored. No account, device or app information is sent (not even the phone model); like any web request, GitHub can see your IP address.
- **When a new version is out:** with background watch, one system notification; otherwise a card on Home the next time you open the app. Each version is announced only once, and **Skip this version** silences it. Review your settings, then tap **View on GitHub** to open the release page. You download and install the new APK yourself.
- The ↻ button next to **Check for updates** in Settings checks at once and shows a newer release if available. The installed version is at the bottom of Settings.
- **No internet or a failure:** nothing is shown; it tries again next time.

## Good to know

- **Before uninstalling, tap Settings → Restore before uninstalling.** It returns every app to its original state and then tells you whether it is safe to uninstall. Uninstalling or clearing app data also removes the record of the original state, so hidden apps stay hidden. After reinstalling, such apps show as "Hidden · no record" and can be unhidden in Settings → **Apps left hidden (only after a reinstall)**. Without a record this turns the indicator setting on rather than restoring an exact original, and apps the system excludes from the indicator may still not show it. However, shared app groups and some internal system apps cannot be unhidden there after their records are lost. Restarting the phone sometimes brings the indicator back, but it depends on the app.
- Android sometimes turns the indicator back on (restart, app update, OS policy). The app detects this and lists the app under **Apps to reapply** on Home.
- Reapply reminders share one notification showing how many apps need attention. While background watch is running, it checks updated apps first and notifies you if any still need attention. This refers to **hiding the blue location indicator**, not a problem with the other apps themselves. Tap the notification to see the remaining apps and their reasons on Home.
- If an app no longer requests location permission after an update, it leaves the managed list automatically (Home briefly says so and History keeps the reason). Its original-state record is kept.
- With **automatic reapply on open** enabled and a connection ready, bluedotOFF checks your registered apps when you return from another app, even if Android did not report a change. This can take a few seconds for a long list. With background watch off, bluedotOFF does not monitor changes in real time while closed.
- If both location permissions remain granted and only the visibility flags for denied access changed, the app checks the same installation and its state twice before it can hide the dot again while open. This exception excludes restore requests, excluded apps and background monitoring.
- Tap ↻ next to **Last checked** on Home to check at any time. Changes missed while bluedotOFF is fully closed are checked the next time you open it. Reapply notifications cannot report them right away, and notifications may not arrive in power saving mode.
- If the connection drops or the state cannot be confirmed, the app does not report success and stops changing things. If you see **Restore needs review**, do not clear app data; connect again and recheck.
- **Reset this app's pairing** only clears this app's connection data. To remove the phone's record, go to Wireless debugging → Paired devices → bluedotOFF → Forget.
- Apps whose indicator was already off stay off after restoring (that is their exact original state). Exception: an app you installed that shows **Hidden · no record** (left hidden by an earlier install) and that you add again counts as hidden by bluedotOFF, so restoring turns its indicator on. To turn the indicator on without registering, unhide apps in Settings → **Apps left hidden (only after a reinstall)**.

## Language

English, Korean, Spanish, Brazilian Portuguese, Hindi, Traditional Chinese, Simplified Chinese, Japanese, German and Indonesian. The app follows the phone's language; any other language shows English. To pick a language just for bluedotOFF, use Settings → **Language** in the app (or Android Settings → Apps → bluedotOFF → Language).

Translations other than English and Korean are new — if a sentence reads wrong, please report it ([Questions and bug reports](#questions-and-bug-reports)). A translated app does not mean every regional model is supported: Chinese mainland models have not been tested, and when the app cannot confirm the parts of Android it uses, it stops without changing anything.

## Questions and bug reports

Please open an issue in this repository's [Issues](../../issues). If the app stopped making changes (for example **Restore needs review**), do not clear app data; ask in Issues instead. Do not post personal information (phone numbers, accounts, location history screens, etc.). Tapping Settings → About & support → **Copy and send diagnostic info** opens your mail app; sending it or pasting it into an issue helps a lot. It contains the device, Android and app versions, the compatibility check result, the automatic management and scope settings and the number of registered and applied apps and, for apps that need checking, their state and reason. For a single app, it can also compare a fresh read with the saved installation identity, app revision, original indicator state, ownership and safety conditions. The firmware fingerprint and the full profile last verified in the current app process are compared separately, and saved failure reasons have fixed categories. Unavailable comparisons are marked unknown; the underlying identifiers and values are not included. The report does not include app names or location history. It also includes the last ten background watch connection events with approximate ages, and separate totals for the latest background and app-open reapply work.

Starting with 1.3.6 build 78, diagnostics show when the watch last responded, the Android power settings observed before a disconnect, and whether Android accepted a watch-stop notification. They also include recent exit reasons for the main bluedotOFF app process when Android provides them. These details cannot establish whether Samsung put the app to sleep or why the separate watch helper exited. Version 1.4.0 includes the latest verification retry count, planned wait and result in diagnostics without naming the app.

## Privacy and security

- The network permission is used for the on-phone Wireless debugging connection (127.0.0.1), Android's local service discovery (NSD) that finds its port, and the optional [update check](#update-check). **With the update check off, bluedotOFF does not use the internet at all.** Diagnostic reports you choose to send and files you save to another service can leave your device. The selection file contains app identifiers and signing fingerprints in plain text. Store it somewhere private.
- The background watch helper opens no external port and accepts only fixed requests from this app (signature checked).
- In Shizuku mode, the only thing bluedotOFF asks Shizuku to run is its own fixed start script for that helper.
- Connection keys are encrypted with the phone's secure storage (AndroidKeyStore) and are not backed up.
- Pairing codes and keys are never written to logs or the clipboard.
- The full-screen notification permission only keeps the **Enter code** prompt on screen while you pair (only while the phone is unlocked; it never opens a screen by itself).
- For the apps you pick, the only thing changed is one "user sensitive" display flag of the precise location permission (FINE permission flag `0x100`). The permission itself and usage history are not changed. The only other changes come with [automatic management](#manage-wireless-debugging-automatically): turning Wireless debugging on/off, turning off Android's 7-day expiry for debugging authorizations (put back when automatic management is turned off or by **Restore before uninstalling**), and the permission bluedotOFF gives itself for that. After **Restore before uninstalling** has restored every app, the same permission turns USB and Wireless debugging off. Lifting battery restrictions for bluedotOFF is optional and only happens when you approve it in Android's own dialog.

---

## For developers

Requires JDK 17, Android SDK 37, build-tools 36, NDK 27.2.12479018 and CMake 3.22.1.

```powershell
.\gradlew.bat :core:test :app:testLocalDebugUnitTest :app:testLocalReleaseUnitTest :app:assembleLocalDebug :app:assembleLocalRelease :app:lintLocalDebug :app:lintLocalRelease
```

- Output: `app/build/outputs/apk/local/debug/app-local-debug.apk`, `app/build/outputs/apk/local/release/app-local-release.apk`
- Release signing is read from `../.private/bluedotOFF-release.properties`, outside the source tree. Never share or commit that file or the key.
- Release builds are shrunk with R8. The helper is launched by name, so keep the rule in `app/proguard-rules.pro`.
- Scripts in `scripts/`, project rules for contributors in [AGENTS.md](AGENTS.md), and history in [docs/CHANGELOG.md](docs/CHANGELOG.md) (Korean).

### License

You can use and modify the app for free for your own noncommercial use. You may share the unchanged official APK or complete official source free of charge for noncommercial purposes. Keep the license and all notices intact.

We welcome bug fixes and translations through [issues](https://github.com/mattewbel/bluedotOFF/issues), [pull requests](https://github.com/mattewbel/bluedotOFF/pulls) and public forks needed for noncommercial contributions to this project.

**Commercial use, separate distribution of modified source and sharing unofficial APKs require prior written permission.** This includes free and rebranded builds.

See [LICENSE](LICENSE) for details. [Apache 2.0 rights already granted for 1.4.0](https://github.com/mattewbel/bluedotOFF/blob/1.4.0/LICENSE) remain valid. [Third-party licenses and notices](app/src/main/assets/licenses/) still apply.
