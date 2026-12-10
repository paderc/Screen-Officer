# AI verification record

Codex helped draft the M3 changes and tests. The app has no runtime AI. Test inputs were fictional and emulator checks used a fresh profile with built-in apps.

| AI suggestion | Requirement and review | Decision and evidence |
| --- | --- | --- |
| Test that reaching a category limit interrupts a matching app. | Two one-minute-rule members with 30,000 ms each reach the limit. When the second member has 29,999 ms, the shared limit is still 1 ms away even if an unrelated app has used 60,000 ms. The unrelated app stays outside the rule in both cases. | Used the boundary and the unrelated-app checks in `BlockPolicyTest.aCategoryBlocksAtTheCombinedLimitOfItsMatchingApps`. |
| Replace the rotary duration picker with direct entry. | The existing rule format accepts whole minutes from 1 through 1440. A value of 0 must expose a useful error and leave storage unchanged. A valid 60 minutes must save, and the meaning of the number field must be available to accessibility services. | Accepted a labeled numeric field with an explicit range and error semantics. `LimitAccessibilityInstrumentedTest` checks both outcomes through the editor. |
| Use Android's installed-app list to build the picker. | Choosing an eligible app needs its package and label. Usage Access is needed later to measure time. Essential phone controls must remain excluded from the picker. | Removed the 30-day usage query. The new `AppCatalogInstrumentedTest` reproduced the empty picker with Usage Access off on the pre-fix APK. The same assertion is part of the M3 regression suite. |

