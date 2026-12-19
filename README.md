# CalLift X for Android

An Android app (phone) and a simple Wear OS rest timer (watch).
The phone app shows CalLift X offline and can pull steps, calories burned and weight from Health Connect (Samsung Health syncs into it).

## Get a download link anyone can use
1. Create a free account at github.com and make a NEW repository (public is simplest).
2. Upload ALL files from this folder, including the hidden `.github` folder (drag the whole folder into "Upload files").
3. Open the "Actions" tab and wait for "Build CalLift X" to finish (about 5 minutes). If it did not start, click it and press "Run workflow".
4. Open the "Releases" section on the repository's main page. CalLiftX.apk is on it.
5. Send people the link to that release. They open it on their Android phone, download the .apk and allow "Install unknown apps" when asked.

Notes
- These are test-signed (debug) builds. Updating to a newer build later may require uninstalling first, so use Profile > Backup > Export in the app before updating.
- The watch timer is a separate file (CalLiftX-watch-timer.apk) and must be installed on the watch over Wi-Fi debugging (adb). It is not synced with the phone.
- Library versions in the .gradle.kts files are from memory. If the build fails on a version number, change it to the latest one shown in the error or on Google's Maven site.
