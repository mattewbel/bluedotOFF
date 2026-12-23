<p align="center"><img src="docs/screenshots/icon.png" width="80" alt=""></p>
<h1 align="center">bluedotOFF</h1>

<p align="center"><b>English</b> · <a href="README.ko.md">한국어</a></p>

**Hide the blue location dot for apps you trust on your Galaxy.** Location permissions and usage history stay intact.

**[Download the 2.0.2 APK](https://github.com/mattewbel/bluedotOFF/releases/download/2.0.2/bluedotOFF-2.0.2-release.apk)** · [Latest release](https://github.com/mattewbel/bluedotOFF/releases/latest)<br>
[Setup guide](docs/guide/README.en.md) · [User manual](docs/manual.md)

Samsung One UI 9 or later · Android 17 or later · ARM64 · No root, ads or tracking

> **Updating? Keep your existing app.** Open the APK and tap **Update**. Uninstalling or clearing app data erases the records needed to restore your settings.

![Sunlit Sea and Cat on Home, the app picker and four matching widgets](docs/screenshots/promo-en.gif)

## What changes?

Apps like Maps and Weather can keep using location without showing their blue dot. To stop an app from accessing your location, change its permission in your phone’s settings.

<p align="center"><img src="docs/screenshots/before-after-en.png" width="590" alt="Before applying, the blue location indicator appears in the top right of the status bar. Afterwards it is hidden."></p>

## First install

1. Select **Download the 2.0.2 APK** above, then open and install it. On the GitHub release page, look under **Assets** for the file ending in `-release.apk`.
2. For most phones, tap **Start with Wi-Fi**. Follow the [illustrated guide](docs/guide/README.en.md) for Developer options and pairing.
3. Choose a management method and start with **Regular apps**. On Home, tap **Add apps**, pick apps you trust and tap **Review selected apps**. Only apps with precise location access are eligible.

## Already using bluedotOFF?

After updating, open **Settings → Version** to check your registered app count and saved reapply and watch preferences. If the update notice appears on Home, you can also tap **View settings summary**. See the table below to reconnect. [What’s new in 2.0.2](https://github.com/mattewbel/bluedotOFF/releases/tag/2.0.2) · [What’s new in 2.0](https://github.com/mattewbel/bluedotOFF/releases/tag/2.0.0)

## Features

- **Reapply automatically when opened** checks for returning dots when you come back. With a direct connection and automatic wireless debugging management, Home also checks when Wi-Fi reconnects.
- **Background watch** checks for changes while the app is closed. A dot may still appear briefly during power saving or reconnection.
- **Refresh on the widget** checks your apps and reapplies hiding where possible.
- **History → ⋮** shows recent reapplications and last night’s watch activity.
- **Settings → Transfer selection list** brings your app choices to a new phone. Permissions and restore records stay on the old phone.

## Home and widgets

Preview Classic, Status, Sunlit Sea, Cat and Jar Garden in **Settings → Home theme**, then tap **Apply theme**. The widget follows your choice. Tap a screenshot to enlarge it.

| Sunlit Sea | Cat |
|:---:|:---:|
| <a href="docs/screenshots/en/home.png"><img src="docs/screenshots/en/home.png" width="252" alt="Sunlit Sea Home"></a><br><a href="docs/screenshots/en/widget-sea.png"><img src="docs/screenshots/en/widget-sea.png" width="252" alt="Sunlit Sea widget"></a> | <a href="docs/screenshots/en/cat.png"><img src="docs/screenshots/en/cat.png" width="252" alt="Cat Home"></a><br><a href="docs/screenshots/en/widget-cat.png"><img src="docs/screenshots/en/widget-cat.png" width="252" alt="Cat widget"></a> |

| Classic | Status |
|:---:|:---:|
| <a href="docs/screenshots/en/classic.png"><img src="docs/screenshots/en/classic.png" width="252" alt="Classic Home"></a><br><a href="docs/screenshots/en/widget.png"><img src="docs/screenshots/en/widget.png" width="252" alt="Classic widget"></a> | <a href="docs/screenshots/en/status.png"><img src="docs/screenshots/en/status.png" width="252" alt="Status Home"></a><br><a href="docs/screenshots/en/widget-status.png"><img src="docs/screenshots/en/widget-status.png" width="252" alt="Status widget"></a> |

<sub>Version 2.0.0 rendered with sample apps. Home shows management on open. The widgets show background watch running.</sub>

## Connection methods

Wi-Fi lets you set up bluedotOFF on the phone itself. Shizuku is optional.

| Method | During use | After the watch stops or your phone restarts |
|---|---|---|
| [Direct](docs/guide/README.en.md) | USB debugging can be off if you only manage apps on open. Background watch requires USB debugging. | Automatic watch recovery needs Wi-Fi, USB debugging and automatic management of wireless debugging. |
| [From a PC](docs/manual.md#no-wi-fi-start-from-a-pc) | No Wi-Fi needed. Leave USB debugging on after unplugging the cable. | Run the start command again from your PC. |
| [Shizuku](docs/manual.md#already-use-shizuku-connect-through-shizuku) | Authorize bluedotOFF in Shizuku. Keep **either USB or wireless debugging** on. | Start Shizuku again first. |

Unlock once after restarting. For automatic recovery, enable **Background watch** and **Reapply automatically when opened**. Some banking and payment apps may refuse to open with debugging enabled.

**Manage wireless debugging automatically** also disables the expiry of debugging authorizations for computers already trusted by this phone. [How it works and how to undo it](docs/manual.md#manage-wireless-debugging-automatically)

## Tested devices

The developer tested **Galaxy Z Fold7**. Users reported results for specific features on the following devices.

Galaxy Z Fold8, Galaxy A24 4G, Galaxy S24+, Galaxy S25, Galaxy S25 Ultra, Galaxy S26, Galaxy Z Flip6

Features and versions tested vary by model. [See the device reports by feature](docs/manual.md#tested-devices)

## FAQ

**What if the blue dot comes back?**<br>
Check your connection and open bluedotOFF. **All were hidden last time** refers to an earlier check. If Home shows **Apps to recheck**, check their status first. Open **Apps to reapply**, choose the apps and confirm. [Watch and recovery conditions](docs/manual.md#background-watch)

**How do I undo changes or uninstall?**<br>
Use **Restore apps** on Home for some or all apps. Before removing bluedotOFF, run **Settings → Restore before uninstalling** and wait for the app to confirm you can uninstall.

**What if a restore can't be verified?**<br>
Keep the app and its data. Reconnect, then retry the record check on Home. [Troubleshoot restore records](docs/manual.md#if-your-restore-records-need-attention)

## Help and support

[Report a problem](https://github.com/mattewbel/bluedotOFF/issues/new?template=report.yml) · [Device reports and questions](https://github.com/mattewbel/bluedotOFF/issues) · [Privacy and security](docs/manual.md#privacy-and-security)

GitHub issues are public. Diagnostics are optional. To email them privately, use **Settings → About & support → Copy and send diagnostic info**.

All features and themes are free for personal, noncommercial use. [Ko-fi support](https://ko-fi.com/bluedotoff) is optional. [How to request supporter credits](docs/manual.md#supporter-credits)

## License

You can use and modify the app for free for your own noncommercial use. You may share the unchanged official APK or complete official source free of charge for noncommercial purposes. Keep the license and all notices intact.

We welcome bug fixes and translations through [issues](https://github.com/mattewbel/bluedotOFF/issues), [pull requests](https://github.com/mattewbel/bluedotOFF/pulls) and public forks needed for noncommercial contributions to this project.

**Commercial use, separate distribution of modified source and sharing unofficial APKs require prior written permission.** This includes free and rebranded builds.

See [LICENSE](LICENSE) for details. [Apache 2.0 rights already granted for 1.4.0](https://github.com/mattewbel/bluedotOFF/blob/1.4.0/LICENSE) remain valid. [Third-party licenses and notices](app/src/main/assets/licenses/) still apply.

<details>
<summary>Verify a download and build from source</summary>

Compare the APK's SHA-256 with the [official checksum](https://github.com/mattewbel/bluedotOFF/releases/download/2.0.2/bluedotOFF-2.0.2-checksums.txt). [Build and test](docs/manual.md#for-developers) · [Changelog in Korean](docs/CHANGELOG.md) · [Contributor notes](AGENTS.md)

</details>
