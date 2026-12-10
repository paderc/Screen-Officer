# M3 release and demonstration checklist

## Week 14 release preparation

- [ ] Ask a teammate other than the person who wrote the setup instructions to build and run the selected version using the [README](../../README.md). Record the source ZIP or immutable tag, device or emulator API level, outcome, and any setup step that needed clarification.
- [ ] Finish the [test summary](TEST_SUMMARY.md), [accessibility checks](ACCESSIBILITY.md), [data and risk checklist](PRIVACY_AND_RISKS.md), [two peer-session notes](USABILITY.md), and [three checked examples](../../AI_USE.md). Keep pending or failed checks marked as such.
- [ ] Confirm the lecturer's decision on the offline-only route. If approved, attach the [separate networking exercise](../examples/networking/README.md) with its request, response, error, offline fallback and recovery evidence.
- [ ] Rehearse the five-minute flow below on the APK paired with the submitted source. Record the rehearsal result and any fix that needs a recheck.

## Five-minute demo

Prepare a clean emulator with a fictional reminder, both permissions available, and a one-minute Clock soft limit that is close to being reached. Install the APK paired with the submitted source. The build identifier is in the [test summary](TEST_SUMMARY.md).

| Time | Show |
| --- | --- |
| 0:00–0:45 | Explain how an adult student uses a voluntary limit to pause distracting phone use. Show the permission descriptions on **Limits**. |
| 0:45–2:15 | Show the Clock limit and its daily duration. Reopen ScreenOfficer to show the rule persists. Open Clock, show the block and choose **Go home** or **Continue for 5 more minutes**. |
| 2:15–3:15 | Disable **ScreenOfficer app blocking** in Android Settings. Return to the app and show the status, saved rule, and available usage. Explain how local Android data supports an offline task and what stops when access is disabled. |
| 3:15–4:30 | Show an automated test with its expected result, an accessibility check and any recorded peer observations. Connect an actual observation or defect to the corresponding improvement. |
| 4:30–5:00 | Show the source snapshot and its APK. Name a limitation and a practical next iteration. |

## Week 15 WIKAMP handoff

- [ ] Verify `ScreenOfficer-M3-source.zip` and `ScreenOfficer-M3-debug.apk` together. The ZIP should contain the Gradle wrapper, source, and evidence. Compare the APK SHA-256 with the value in the [test summary](TEST_SUMMARY.md).
- [ ] Confirm the ZIP contains both completed anonymised peer summaries. If the evidence changes, refresh the ZIP from the same source snapshot. Keep local settings, credentials, generated output, and personal demo or participant data out of the ZIP.
- [ ] Submit the source ZIP and matching APK in the M3 assignment. The ZIP includes the README, test summary, usability notes, accessibility and data/risk notes, `AI_USE.md`, and known limitations.
- [ ] Each team member completes their [individual contribution note](CONTRIBUTION.md) and an individual code discussion without generative AI. Bring one concrete implementation or testing decision to discuss.
