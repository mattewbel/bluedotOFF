# Illustrated connection guide

This guide walks through first-time setup on Samsung One UI 9. Tap the progress indicator to see the status of each step. Completed steps are skipped automatically. The illustrations highlight controls. Screen wording and layout may vary by version. [한국어 가이드](README.md) · [Back to README](../../README.md)

## 1. Choose a connection

If you can connect to Wi-Fi, tap **Start with Wi-Fi**. Without Wi-Fi, tap **No Wi-Fi? Start from a PC** at the Wi-Fi step. If you already use Shizuku, choose **Other ways to connect → Connect with Shizuku**.

## 2. Notifications and developer options

Allow notifications to enter the pairing code from the notification shade. You can continue without them. If developer options are not enabled, open Settings → About phone → Software information and tap **Build number** seven times.

![Notifications](en/notifications.svg)
![Build number](en/developer.svg)

## 3. Wi-Fi and wireless debugging

Connect to Wi-Fi and allow nearby devices when prompted. In Developer options, turn on **Wireless debugging**, then tap **Pair device with pairing code**.

![Wi-Fi](en/wifi.svg)
![Nearby devices](en/nearby.svg)
![Wireless debugging](en/wireless.svg)
![Pairing code screen](en/code-page.svg)

Keep the code dialog open. In the bluedotOFF notification, tap **Enter code**, enter the six digits and send them. Without notifications, open Settings and bluedotOFF in split screen to enter the code. If you close the dialog, request a new code.

![Notification input](en/code-input.svg)
![Split screen input](en/manual.svg)

## 4. Check the device and choose management

Wait for the compatibility and restore-record checks. Follow the guidance if a problem appears.

Choose a management method.

- **Only when you open the app** connects with wireless debugging while needed and turns it off after use. Follow the prompt to allow system setting changes.
- **Automatic background watch** uses background monitoring. Read the five-second notice and enable USB debugging. Exempting the app from battery restrictions is optional. Tap **Not now** to skip it. USB debugging must stay on.
- **Manage manually** leaves automatic management off. Turn off wireless debugging yourself after use.

Automatic wireless management also disables Android's seven-day debugging authorization expiry, including for computers you have authorized. Only authorize computers you trust. Turning it off or using restore before uninstall returns that setting to its previous value.

## 5. Choose scope and finish

Start with **Regular apps**. Choose **Include system apps** to see system apps and groups of apps that share a setting. Groups must be applied and restored together. You can change the scope later in Settings.

After the final check, the app opens Home.

On Home, tap **Add apps**, select apps and tap **Add** with the selected count. Review the selection, then hide the indicators. Apps must have precise location permission. Keep the screen open during the operation. If indicators return, use **Reapply** on Home to check them.

## Other connection methods

- **PC** starts background monitoring without Wi-Fi. Choose Windows or Mac and prepare Android SDK Platform-Tools as instructed. Enable USB debugging, connect the cable and authorize the connection. Run the command shown in the app from the platform-tools folder. See the [PC instructions](../manual.md#no-wi-fi-start-from-a-pc) for details. After a reboot or app update, start it again from the PC.
- **Shizuku** is available if you already use it. Run Shizuku without root and authorize bluedotOFF. This method uses background monitoring and requires USB or wireless debugging to remain on. The app skips wireless pairing steps. Start Shizuku first after rebooting.

## Restore before uninstalling

On Home, tap **Restore apps → Restore all**, or use **Choose apps** for individual selections. If a restore needs verification, keep the data and reconnect to check again.

Before uninstalling, open Settings → **Restore before uninstalling**. Wait for the completion message before removing the app. Deleting it first removes the original-state records. After reinstalling, **Apps left hidden (only after a reinstall)** can turn the dot back on for some apps, but cannot reconstruct the original state without records. With Shizuku, the restore process leaves debugging settings on for other uses.
