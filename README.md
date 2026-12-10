# ScreenOfficer

ScreenOfficer is an Android prototype for people who want to spend less time in distracting apps. The phone owner can set a daily limit, see how much of it they have used, and choose what to do when the limit is reached.

## What the app does

- **Limits** shows today's usage for every scheduled limit. Add limits for individual apps, groups and categories, name shared limits, or add installed apps to a preset category from the app picker.
- **Weekdays** shows the limits scheduled for the selected day. Use **Set time** to change one limit's allowance for that weekday. New limits start with all seven days selected.
- **History** has a weekly usage chart with comparisons to the previous week and the previous four weeks, plus a calendar for daily totals and per-app usage. Saved days remain available after Usage Access is turned off.
- **Settings** includes appearance, a shortcut to Android's TalkBack settings, soft-block extensions, hard-block protection, and controls for permissions and local data.

## Build and run

1. Use the submitted source ZIP, or clone the repository and check out the full commit ID recorded for the submission. Open the `ScreenOfficer` folder in Android Studio.
2. Install Android SDK Platform 37, SDK Build-Tools 36.0.0, and Platform-Tools in SDK Manager. Use the bundled Android Studio JBR if it is Java 25, or install another Java 25 JDK. For a command-line build, set `JAVA_HOME` to that JDK and set `ANDROID_HOME` to your Android SDK location, or let Android Studio set the SDK path in `local.properties`. The Gradle wrapper downloads Gradle 9.6.0 and dependencies on the first build if they are missing.
3. Start an API 37 emulator, or connect a test Android phone with USB debugging. The project declares Android 7.0 (API 24) as its minimum. Use API 37 to reproduce the demonstration target.
4. In Android Studio, run the `app` configuration. Alternatively, run these commands from the repository root in PowerShell.

   ```powershell
   cd ScreenOfficer
   .\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
   .\gradlew.bat :app:installDebug
   .\gradlew.bat :app:connectedDebugAndroidTest
   ```

   On macOS or Linux, use `sh ./gradlew` in place of `.\gradlew.bat`. Connect or start the test device before the install and connected test tasks. The debug APK is at `ScreenOfficer/app/build/outputs/apk/debug/app-debug.apk` relative to the repository root.

## Try the main task

1. On a clean emulator, open ScreenOfficer and select **Add a limit**. Choose **Clock**, continue, and enter **1** for **Daily limit in minutes**. Select **Soft block** and **Save limit** with a fictional reminder such as “Time for a study break.” Reopen ScreenOfficer and check that the saved limit is still present.
2. Use the **Usage Access** and app-blocking setup actions on **Limits** to enable both in Android Settings. Settings names can vary by device.
3. Open Clock and wait until its measured use reaches the limit. On the blocking card, choose **Go home** or **Continue for 5 more minutes** with the default soft block setting. Limits shows the cumulative extra time beside the limit. In **Weekdays**, pick a day and select **Set time** on the Clock limit to set that day's allowance using the scrolling picker.
4. For the fallback, turn off **ScreenOfficer app blocking** in Android Accessibility settings and return to Limits. The rule and usage totals remain available while blocking is off. With Usage Access also off, ScreenOfficer explains how to restore access and can still display saved limits. The core task can run in airplane mode once the app is installed.

## Back up and restore

In **Settings → Backups**, choose **Create backup** and check the sections to include. **Limits** includes names, schedules, weekday durations and reminders. **Settings** includes custom category membership. Tap **Choose file** to save the JSON file with Android's file picker.

Choose **Restore backup**, select the file and confirm. Included limits and settings replace their current values. Included history merges by date. Hard block protection still applies to changes made through restore. Android permissions are managed separately.

## Data and limitations

ScreenOfficer is intended for self-management on the owner's device. Android provides app-use times. Rules, settings, reminders, usage summaries and blocking adjustments are held in private local storage. **Clear ScreenOfficer data** removes app-owned data. Android retains and manages its own device usage events and permission grants.

Usage is recorded while ScreenOfficer or its blocking service is active. When detailed events cannot fill a recent past day, History can use Android's foreground totals if they fit within that date. Days may stay partial if Android's stats are missing or span midnight. Enforcement depends on both permission grants and Android's behaviour.