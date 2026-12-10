# ScreenOfficer architecture

ScreenOfficer uses Android usage events to show daily activity and interrupt apps that reach a saved limit. The core flow runs on-device.

```mermaid
flowchart LR
    User["User"] -->|selects apps and saves a limit| UI["MainActivity and Compose UI"]
    Catalog["AppCatalog"] -->|eligible apps| UI
    UI -->|reads and changes limits and settings| Store["RuleStore"]
    Store <-->|reads and writes| Prefs[("Private SharedPreferences")]
    Events["Android UsageStatsManager"] -->|usage events| Usage["UsageRepository and UsageTimeCalculator"]
    Usage <-->|daily summaries| History[("Private history database")]
    Usage -->|daily history, weekly summaries and live totals| UI
    Usage -->|current usage and foreground app| Service["AppBlockingService"]
    Window["Android window events"] -->|foreground app changes| Service
    Catalog -->|category membership| Service
    Store -->|rules, weekday schedules and daily state| Service
    Service <-->|limit check and outcome| Policy["BlockPolicy"]
    Service -->|shows the reached limit| Card["Blocking card"]
    Card -->|soft limit extension| Service
    Service -->|saves the new threshold| Store
```

## Follow a limit through the app

1. The Compose screens keep navigation, app selection and draft fields in `rememberSaveable`. **Save limit** validates the draft and writes it through `RuleStore`. Private preferences hold limits, weekday schedules and durations, category assignments, settings, extensions and daily resets.
2. `UsageRepository` reads Android usage events and the blocking intervals recorded by `AppBlockingService`. `UsageTimeCalculator` excludes those intervals from foreground usage. The repository archives per-app totals by local date in SQLite. **History** reads these summaries when a date is selected.
3. `AppBlockingService` checks the foreground app against the current weekday's rules. It applies today's usage reset offset and adds the selected apps' time for shared limits. `BlockPolicy` gives a reached hard limit priority over a soft one. Soft blocks use the configured extension. `RuleStore` checks the selected hard protection before accepting changes that weaken a hard block.

## Permission fallback

When Usage Access is off, ScreenOfficer shows an unavailable state for live usage and a route to Android Settings. Saved limits and archived history remain available. With Usage Access enabled and the accessibility service off, the app measures usage and records history while it is open. Re-enabling the service restores blocking and background history collection.

[Compose UI](../app/src/main/java/com/example/screenofficer/MainActivity.kt) · [RuleStore](../app/src/main/java/com/example/screenofficer/RuleStore.kt) · [UsageRepository](../app/src/main/java/com/example/screenofficer/UsageRepository.kt) · [UsageTimeCalculator](../app/src/main/java/com/example/screenofficer/UsageTimeCalculator.kt) · [Blocking service](../app/src/main/java/com/example/screenofficer/AppBlockingService.kt) · [Rules and block policy](../app/src/main/java/com/example/screenofficer/AppRule.kt)
