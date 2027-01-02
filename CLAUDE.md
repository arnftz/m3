# M³ project handover

## Product direction

M³ is a personal Android money tracker for India. The everyday workflow should be to pay or receive money as usual, have M³ record it in the background, and add a category with minimal effort. The owner dislikes the current visual design and finds navigation less intuitive than Realbyte Money Manager. Use Realbyte as a reference for interaction clarity and record detail. Prioritize reliable collection and fast categorization before redesigning the ledger or adding reports.

When the owner says “tag a payment,” the immediate request is to choose its **expense category**, optionally including a subcategory. Free-form tags in the detailed editor are a separate optional field. The owner asked for a pop-up notification or small overlay so this can happen without opening the main app.

## Status (2 January 2027, version 0.10.0)

Version 0.10.0 (code 14, schema 7) adds **outings** (see below). It was installed on the owner's phone on 2 January 2027 at 20:50 with its data intact. The copies taken before it are in `.android-dev/phone-backup-0.10.0/` and, on the phone, `no_backup/before-0.10.0/`.

Version 0.9.3 (code 13) makes payment rows show which way money went (see **Payment rows** below) and revises the categories. It was installed on the owner's phone on 2 January 2027 at 20:26 with its data intact. The copies taken before it are in `.android-dev/phone-backup-0.9.3/` and, on the phone, `no_backup/before-0.9.3/`.

To change the phone's data directly, when the owner asks for it: stop the app, edit a fresh copy on the computer with checks, compare hashes, write it back into the same file, then open M³ again, because a stopped app hears no payments.

Version 0.9.2 (code 12) adds **money held for others** on Home (see below). It was installed on the owner's phone on 2 January 2027 at 00:00 with its data intact. The copies taken before it are in `.android-dev/phone-backup-0.9.2/` and, on the phone, `no_backup/before-0.9.2/`.

Version 0.9.1 (code 11) was installed on the owner's phone on 1 January 2027 at 19:19 with its data intact. It adds the new logo, the scanned-code change, the summary-alert fix and the Personal Care category. The copies taken before it are in `.android-dev/phone-backup-0.9.1/` and, on the phone, `no_backup/before-0.9.1/`. OxygenOS refuses an install while the phone is locked. The paragraph below is about the version before it.

The revised 0.9.0 (version code 10), with the Codex work below, was installed on the owner's phone on 1 January 2027 at 12:27 with its data intact. An earlier 0.9.0 had the same version code, so compare the APK's SHA-256 to tell builds apart. Builds for the phone use `~/.android/debug.keystore` through `scripts/emulator.sh build`. The database is schema 6. The copy taken before the install is in `.android-dev/phone-backup-0.9.0-revision/`, which Git ignores. The popup still has to be confirmed with a real payment.

**Open findings:** the whole code was audited on 2 January 2027. `AUDIT.md` lists what to fix, most important first. Tick a finding there when it is fixed.

## Latest work from Codex

- Work is on `new-views`. Commit `d9c301e` holds the original Claude changes and the Codex follow-up.
- The design reference is the owner's downloaded `M³ new views.html` in the repository root, which is not in Git. The approved variants are **Home B** and **Budgets A**. The owner also asked for every chart to stay visible when its data is missing. Keep the gray placeholders, the balance forecast when there is enough history, and the neutral empty days in the Payments calendar.
- Codex checked the nine applicable boards against the app and revised the differences. `TransactionScreen.kt` now routes Add Budget, Change Budget and Settings as full pages without the bottom tabs. Home before a starting balance has its month switcher and three totals. Cash Flow and Spending use the artifact's chart sizes and order. Spending's extra payment and category details remain reachable below the overview. Settings uses compact status and disclosure copy. All 95 icon instances across the selected boards matched the updated vector paths and stroke widths in `LedgerIcons.kt`.
- Latest build is `app/build/outputs/apk/debug/app-debug.apk`. Gradle built the app and test APKs, and `apksigner verify` passed. The emulator instrumentation suite passed. Live and empty screens were checked on the emulator, and a demo budget was created, edited and removed through the new full-page editor. For instrumentation diagnostics, run `adb -s emulator-5580 shell am instrument -w -r dev.m3.tracker.test/dev.m3.tracker.LedgerUpgradeTest` after installing both APKs. The raw flag exposes the completion code that the wrapper can otherwise miss.
- Codex verified the phone connection and read the installed version. The prior Claude session already handled the opening balance before January. Claude installed this build later, when the owner asked for it.
- The nine-screen **pre-fix** visual comparison is in `.android-dev/shots/m3-artifact-comparison.pdf`. Post-fix emulator captures are in `/tmp/m3-revision-review/` if still available.

### Where to find the chats

The main Codex conversation for this handover is stored locally at:

```text
~/.codex/sessions/2027/01/01/rollout-2027-01-01T10-41-37-01a2cfa9-211d-7b23-b726-1140e45ca628.jsonl
```

Codex stores its other sessions in `~/.codex/sessions/YYYY/MM/DD/`. The rollout JSONL contains many event types. For the conversation, read `response_item` records where `payload.type` is `message` and `payload.role` is `user` or `assistant`. The most relevant turns start with “do it”, “verify all the screens and icons”, and “make the changes”.

The preceding Claude Code session is at `~/.claude-dato/projects/-home-arnftz-Projects-Personal-m-3/5576ac3e-2032-4041-bcd8-81792c14a26a.jsonl`. The chart-placeholder request is near line 1642. The prior session hit its usage limit while reading chart code.

## Product and data notes

**Popup.** Every new payment opens a card, including repeat payees. `PaymentOverlay` shows it as a floating window (`TYPE_APPLICATION_OVERLAY`), because OxygenOS blocks activities started from the background even with "display over other apps". Dialogs and dropdowns cannot open from that window. Apps such as Google Pay can hide floating windows, so the card may only appear after leaving them. `PaymentPrompt` also posts a notification, removed once the card has focus. `PaymentPopupActivity` shows the same card from the notification or a Sort button. `PaymentCard.kt` is the card: one tap saves, then Undo, and it closes itself after five seconds.

**Spending, Friend or Savings.** Money lent or saved is a transfer to a `DEBT` or `SAVINGS` account, one account per friend, so it never counts as spending. `payee_accounts` remembers such payees; the popup suggests them again but never files them without a tap.

**Design.** The owner picked a mix of three mock-ups: a treemap on Spending, a bubble calendar in Payments and one-tap tiles in the popup, all in one style (white, near-black ink, bright green fills, Familjen Grotesk). Do not copy Dato Khata's look. `LedgerTheme.kt` and `LedgerIcons.kt` hold the style. Bright green is a fill only; text uses `colorScheme.primary` or `ledger.income`. Category names keep their emoji in storage but are shown without it.

**Logo.** On 1 January 2027 the owner chose M³ in Almendra Display, white with a green 3 on near-black, after turning down every picture idea. **Spirax** and **Romanesco** are the runners-up they asked to keep on record. All three are drawn in `design/logo/`. The app icon is `mipmap-anydpi/ic_launcher.xml`, with its lines thickened for small sizes and a one-colour version for themed icons. It has been on the phone since 0.9.1.

**Payment rows.** `PaymentRows.kt` draws every payment in a list. The owner picked option C with B's icons from mock-ups (`.android-dev/mockups/money-in-out/`). Money from a friend or savings is green with a "+" and reads "From Ravi"; money to them reads "To Kabir". The mark is the friend's initials with a small arrow in or out. `paymentLines` puts the friends' parts of a split bill on the bill's own row ("₹1,600 for 2 friends", "your part"). If a filter leaves the bill out, each part is a row again. Totals never depend on these rows.

**Outings (0.10.0).** `Outings.kt`. The owner wanted a whole outing (bill, cover charges, travel, paybacks) as one entry that opens to a breakdown. Hold a payment, or use "Group with other payments" in its details, tick the rest and name it. `outings` holds the name and `entries.outing_id` the group, set only on the first part of a split payment; the other parts follow it when loaded. Grouping never changes an amount, category or day, so an outing over two days can show more than one day's total. The row stands at the last money spent, so later paybacks don't move it. Searches, filters, the calendar's day and account pages show the payments themselves (`listLines` and `paymentLines` in `PaymentRows.kt`). The page shows the owner's part by category, then one line per friend. The mock-up is in `.android-dev/mockups/outing/`.

**Backup.** `Backup.kt` writes a zip of the database and receipts to a folder the owner picks, weekly when the app opens, plus restore and CSV export. The files are not encrypted.

The owner wants records stored the way Realbyte does it. `note` is the short title; `notes` is the longer description; `party` is the payee from the SMS. Categories are a managed list in `category_options`. `defaultCategories` only fills a new ledger, so a new default must also be added to the owner's own list. The current list is in `Categories.kt`. One bill gets one category. Keep new categories few. The owner chose not to import old history: the ledger starts fresh for 2027. Keep import, backup and export files out of Git.

## Balance, insights and settings (0.9.0)

The owner could not see their balance, found Accounts too much like settings, and wanted budgets for any category. They chose the Home and Budgets layouts from mock-ups.

- **Money available** (`Balance.kt`): bank, cash and wallet accounts that have a starting balance. Card debt is shown separately and never lowers it. Savings and friends are listed on their own.
- **Home B** (`HomeScreen.kt`): the amount, the month's balance line with a dotted part for bills still due (`stillDue`), then in, out and left over. Gray placeholders keep the chart visible until three days of balance history are available. With one account and no starting balance, Home asks what the bank shows.
- **Money held for others** (`Owed.kt`, 0.9.2): an account can contain money that belongs to friends. The owner chose option B from mock-ups. The big number stays what the bank shows. One line under it gives the owner's part and the rest, naming one friend or counting several, and the chart gets a gray layer for the rest. Tapping the line lists who. It turns red when the balance no longer covers what is owed. Friends with a negative balance and card debt count; what friends owe the owner is never added. With no debt, Home looks as before. Transfers with friends read "to friends" and "from friends", because the money may be held, lent or paid back.
- **The eye button** hides balances only, not payments (`LocalBalancesHidden`). Use `balanceText` for every balance.
- **Insights** (`InsightsScreen.kt`) replaces the Spending tab: **Cash flow** (`CashFlow.kt`), **Spending** (`SpendingScreen.kt`, `SpendingInsights.kt`) and **Budgets** (`Budgets.kt`).
- **Accounts** shows money only. Tapping an account opens `AccountPage.kt`. Alerts, widget, backup, export and import are in `SettingsScreen.kt`, behind the button at the top right.

`scripts/emulator.sh day 2027-01-22` sets the emulator's date, and `seed 2027-01-22` fills the demo data up to it. Invented SMS still carry the computer's real time.

## Checks, plans and splits (0.8.0)

Every total uses `Transaction.spent` and `received`, which take refunds into account. Account balances always use the real amounts.

- **Balance check** (`BalanceCheck.kt`): the owner types what the bank shows. The difference is worked out again from the entries, so adding a missed payment with its earlier date clears it.
- **Split** (`Splits.kt`): the original entry keeps its alerts and becomes the first part; the others point to it with `split_of`. A friend's part is a transfer. Amounts and accounts change only through **Edit split**, and deleting a part deletes the whole payment. A payment with a refund can't be split again or rejoined.
- **Refunds** (`Refunds.kt`): `refund_of` links income to a purchase and lowers the month of the *purchase*, as the owner chose. Anything above the purchase stays income. Undoing a transfer does not bring back a refund link it cleared.
- **Recurring** (`Recurring.kt`, `RecurringReminder.kt`): due dates count from the anchor date. M³ never records a due payment itself. It reminds the day before at about 9 am. Suggestions show on Home only when nothing else there asks for attention.
- **Budgets A** (`Budgets.kt`, `BudgetAlerts.kt`): a list of pace bars for top-level categories and all spending (`''`), with gray tracks before limits are set. Limits are saved one at a time with `setBudget`. A new category can be made while adding a budget. Changing a budget lets only that one alert again. The mark on each configured bar is today. The owner chose one notification at 80% and one when over, each at most once a month, even if spending drops and rises again.
- **Goals** (`Goals.kt`): a target and date on a savings account. `saveAccount` clears them unless they are passed.
- **Trends** (`Trends.kt`): the bars by month and changes inside Spending. The first, partly tracked month is left out of averages.

`scripts/emulator.sh` runs everything on an emulator at port 5580 and refuses real devices: `setup`, `start`, `build`, `install`, `test`, `seed` (invented payments), `tap`, `shot`, `sms` and more.

## Payments from app notifications (0.5.0, wording still to be confirmed)

M³ reads Google Pay and Kotak811 notifications as well as SMS, because the owner finds the 811 ones faster.

- `PaymentAlertListener` is a `NotificationListenerService`. It drops every package except `com.kotak811mobilebankingapp.instantsavingsupiscanandpayrecharge` and `com.google.android.apps.nbu.paisa.user` before reading any text. The owner turns on notification access; Home and Settings link to it. `PaymentInbox` is the single worker for SMS and app alerts.
- `AppAlertParser` in `AppAlerts.kt` was written against made-up wording. Real Kotak811 debits and credits are read correctly. No real Google Pay notification has been seen yet. Kotak811 also sends summaries: "Your December report is ready ✅ ₹… was credited & ₹… was debited from your account." was saved as income on 1 January 2027. Since 0.9.1, period words (report, summary, this month) and alerts with two different amounts, one in and one out, are never payments. Alerts that mention an amount but cannot be read are kept in `noBackupFilesDir/unread-alerts.json` (last 20, no OTPs) and listed in Settings.
- On the owner's phone, Google Pay's "Google Pay" channel (`default`) was off, so nothing arrives from it. Very small payments may produce no alert at all.
- One payment stays one entry. `Ledger.capture` matches an alert to one already heard from another source: same amount and direction, no conflicting account digits or 12-digit reference, within 15 minutes (3 if the names share no word). An equal reference always matches. A source reports each payment once, so equal payments stay separate. `sms_sources.payment` groups the alerts of one payment, also after its entry is deleted. Later alerts only fill in blanks and never open a second popup.
- An app alert without account digits goes to the only bank account if it already has known digits. If the SMS then brings unknown digits, the account is cleared for review.
- To test on the owner's phone without touching their ledger, build a copy with another `applicationId` and run `LedgerUpgradeTest` there. The phone asks to approve each install.

## Quick add, scan and pay from M³ (0.7.0)

- `QuickAddWidget` shows today's spending with scan and add buttons, or only the add button when small. It redraws after every ledger write and every 30 minutes. `QuickAddActivity` asks for an amount and account, saves the entry, then shows the normal `PaymentCard`.
- Quick add entries have a source row with key `app:hand:<uuid>`. They are never matched to an earlier alert, but a later SMS or app alert can attach to them. Cash entries never match an alert, and a deleted quick add does not hide the real payment.
- `PayActivity` opens `upi://pay` links, asks for the amount and starts Google Pay or Kotak811, which ask for the PIN. It records the payment (`app:pay:<time>`) only when the app reports success or the owner says it went through. Signed codes and fixed amounts are passed on unchanged. A checkout started by another app is handed straight to the payment app with its result forwarded.
- **Scanned codes (0.9.1).** One real code scanned on 31 December 2026 opened in Google Pay but the owner got a VPA error. The exact message and code were not kept, so the cause is not proven. The likely one is that UPI apps are stricter with links from other apps than with codes they scan. `ScannedCode.kt` now redraws the untouched text as a QR picture and shares it with Google Pay, which has an image share screen. Kotak811 has none, so it still gets the untouched link. The owner types the amount in the payment app, and `PayActivity` closes itself when the bank's alert arrives, or asks for the amount. Links opened from other apps still work as before. **Still to be confirmed with a real payment.**
- `ScanActivity` reads QR codes with the phone's camera and ZXing (`com.google.zxing:core`), in memory only, and opens UPI ones in `PayActivity`. Home and the widget have a scan button; the widget hides it when narrow.
- Google Pay and Kotak811 both open from M³ on the owner's phone. Whether every shop or person can be paid this way is still unknown: some apps refuse links to personal UPI IDs.
- Never use a plausible UPI ID in a manual test on a real phone: a made-up one can belong to somebody. Use one that cannot exist, and never start a payment app with it.

## Next milestone (built, kept for its rules)

1. **Save the payment first.** A successfully parsed new SMS must durably create a ledger entry even if notifications are disabled, the device is locked, or the owner takes no action. Use the existing category and account mappings. Leave unmatched fields unresolved and visible in the existing review queue.
2. **Prompt for unknown expense categories.** Post a dedicated payment-review notification after the database commit. Show enough context to recognize the purchase, with generic lock-screen text. Offer one-tap actions for a small set of suitable categories and a **More categories** action that opens a compact picker for that transaction. A direct action should save the category, teach the existing payee rule, and dismiss or update that transaction’s notification. Keep optional notes, tags, receipts, and account setup out of the quick path.
3. **Keep repeat payments quiet.** When a learned category already applies, save the expense without a category prompt. For the first SMS from an unfamiliar account, retain the unresolved account independently of categorization. Offer account assignment through the existing review flow. Test suggesting recently used categories alongside the existing defaults before introducing any new model.
4. **Cover the interruptions.** A dismissed or ignored prompt leaves the expense saved and reviewable. A replayed SMS produces one entry and one prompt. Two payments close together can be categorized independently. A stale action on an edited, deleted, or converted entry should safely refresh or dismiss. Capture must also work when notification permission is denied or the channel is disabled.

Start with an Android notification channel and direct actions. A high-importance channel can request a heads-up banner, and Android settings or Do Not Disturb still control whether it appears. Request `POST_NOTIFICATIONS` on Android 13+ with a clear explanation of quick categorization. Consider an opt-in overlay only after testing the notification flow on the target device. Overlay access is special app access, and background activity launches are restricted. [Notification actions and channels](https://developer.android.com/develop/ui/compose/notifications/create-notification) · [Notification permission](https://developer.android.com/develop/ui/compose/notifications/notification-permission) · [Activity launch restrictions](https://developer.android.com/guide/components/activities/secure-bal) · [Overlay permission](https://developer.android.com/reference/android/Manifest.permission#SYSTEM_ALERT_WINDOW)

### Where to make the change

- `KotakSmsReceiver.onReceive` parses the broadcast and calls `Ledger.capture` on its worker. Give `capture` a structured result for a newly committed entry versus a duplicate. Decide whether to prompt from the saved record, using whether it still needs a category.
- Reuse `Ledger.categorize` so notification and in-app choices both update the same learned rule. Move the category suggestion logic out of Compose if it is needed by both surfaces.
- A notification action will run independently of the UI. Load and validate the transaction from storage even after process death. Bind each action to the specific SMS source and entry, since the schema’s integer row IDs can be reused. Recheck eligibility before writing so a replayed or stale action cannot change another entry.
- Exercise the new path with a first-time expense, a repeat expense after tagging, a different payee, duplicate delivery, simultaneous prompts, a cold process, notification permission denied, and an app update over a version-1 database.

## Current implementation

Native Android app with Kotlin, Jetpack Compose Material 3, and SQLite via `SQLiteOpenHelper`. Package `dev.m3.tracker`, version `0.10.0` (code 14), minimum Android API 26, compile and target API 35. The current development path is a locally built debug APK installed over USB. There is no backend, Play release, or SMS inbox backfill.

| File under `app/src/main/java/dev/m3/tracker/` | Responsibility |
| --- | --- |
| `KotakSmsReceiver.kt` | Receives new telephony SMS broadcasts, reassembles parts, parses them, and saves on a single worker. |
| `PaymentAlertListener.kt`, `AppAlerts.kt`, `AppAlertsSection.kt` | Google Pay and Kotak811 notifications: listener, parser, and the Settings section. |
| `QuickAdd.kt`, `ScanActivity.kt`, `QuickAddWidget.kt`, `UpiLink.kt` | Quick add, scan and pay screens, the home screen widget, and UPI link and answer parsing. |
| `KotakParser.kt` | Parses supported Kotak UPI debit/credit templates, amounts, payees, references, and masked account suffixes. |
| `Ledger.kt` and `LedgerModels.kt` | Database migration, CRUD, learned category and account mappings, review flags, transfers, and account balances. |
| `TransactionScreen.kt` | App shell: bottom bar, shared month, permissions, and routes to sheets. |
| `HomeScreen.kt`, `PaymentsScreen.kt`, `InsightsScreen.kt`, `AccountsScreen.kt` | The four tabs. `PaymentRows.kt` holds the payment rows; `LedgerComponents.kt` shared buttons and formatting; `Insights.kt` the month totals. |
| `TransactionSheets.kt` and `AccountSheets.kt` | Entry and transfer editors, category and account assignment, account setup, and receipt UI. |
| `ReceiptFiles.kt` | Copies selected receipt images into app-private files and handles preview and removal. |
| `MainActivity.kt` and `LedgerTheme.kt` | Entry point and current Compose theme. |

### Data and behavior to preserve

- `ledger.db` schema version 7 migrates versions 1 to 6 in place. Tables are `entries`, `categories` (learned payee rules), `category_options`, `accounts`, `kotak_accounts`, `sms_sources`, `receipts`, `payee_accounts`, `balance_checks`, `budgets`, `recurring`, and `outings`. Amounts are positive integer paise, with direction stored separately. Previous entries, timestamps, categories, learned rules, and SMS deduplication keys survive the upgrade. Legacy entries can remain unassigned.
- `categories` remembers the last explicit category and subcategory for a normalized payee and direction. Editing an older entry’s notes or other unrelated details preserves the newer learned rule. An unknown category or unknown SMS account can independently put a record into review.
- Account mappings use the masked bank suffix. Confirming a mapping can resolve other matching pending records. SMS alerts with no suffix are routed only if the owner has explicitly selected a default. Accounts can have dated opening balances.
- `sms_sources` keeps parsed source metadata and a unique deduplication key. A reference-based key incorporates direction so opposite legs can share a reference. Without a reference the receiver uses the SMS timestamp and a hash. Deleted or merged records retain the source key needed to avoid replay. Raw SMS bodies, receipts, and actual transaction data belong on-device.
- A captured debit or credit can be converted into a transfer. The owner chose to link an optional matching opposite-direction alert manually, during conversion or later. Both source references are preserved. Transfers affect both account balances once and are excluded from income and expense totals.
- Accounts, editable details, notes, free-form tags, receipt images, manual transfers, and basic monthly cash flow already exist. 

## Build and test

The project uses Gradle 8.9, Android Gradle Plugin 8.7.3, Kotlin 2.0.21, SDK platform 35, and Java 17 bytecode. JDK 21 was used successfully. There is no Gradle wrapper in the repository. On Linux, `bash scripts/setup-android.sh` sets up the project-local SDK, Gradle, and cache.

```bash
bash scripts/setup-android.sh

export ANDROID_HOME="$PWD/.android-dev/sdk"
export GRADLE_USER_HOME="$PWD/.android-dev/gradle-cache"
.android-dev/gradle-8.9/bin/gradle :app:assembleDebug :app:assembleDebugAndroidTest

adb="$ANDROID_HOME/platform-tools/adb"
"$adb" -d devices
"$adb" -d install -r app/build/outputs/apk/debug/app-debug.apk
"$adb" -d install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
"$adb" -d shell am instrument -w dev.m3.tracker.test/dev.m3.tracker.LedgerUpgradeTest
```

Use the same application ID and signing key when upgrading an existing APK. Uninstalling the installed app deletes its local ledger. An OEM may prompt on-device to approve USB installation. A fresh Gradle dependency cache needs Google Maven. One offline instrumentation build lacked `androidx.collection:collection-jvm:1.4.0`; supplying the official artifact in a temporary local Maven repository allowed both APKs to build without changing project dependencies.

### Verified and pending

- The debug APK was installed over version 0.1.0 on the owner’s Android 15 phone. M³ opened as version 0.2.0, SMS permission stayed granted, and the existing empty database upgraded from schema 1 to 2 with SQLite integrity OK.
- `LedgerUpgradeTest` passed on the phone using a separate seeded test database. It checks existing data migration, Kotak parsing, category learning, account routing, manual and linked transfers, cash flow, receipts, and duplicate replay.
- A real GPay payment produced an SMS with sender `JD-KOTAKD-S` and was missed by the then-installed build, which only accepted the `KOTAKB` header. The current parser accepts both `KOTAKB` and `KOTAKD` with its optional operator prefix and service suffix. The actual SMS body was not supplied. The receiver only sees new SMS broadcasts, so installing a fix does not import historical alerts.
- The Android API 35 emulator received a synthetic SMS with sender `JD-KOTAKD-S` while M³ was in the background. It automatically logged exactly one ₹42.50 Demo Cafe expense with the synthetic reference and flagged the unknown category and account. The owner’s phone ledger was untouched by this simulation.
- Real Kotak debit and credit capture after the upgrade still needs confirmation on the owner’s phone. Use redacted, synthetic fixtures when updating parser coverage. Keep real SMS, screenshots containing personal records, database files, credentials, and signing keys out of Git.

To replay a synthetic debit, use an already booted Android emulator with SMS permission granted to M³ and replace the serial below with its actual serial. Open M³ once after installation, then put it in the background before sending the alert.

```bash
"$adb" -s emulator-5554 emu sms send JD-KOTAKD-S \
  'Rs.42.50 debited a/c XX1245 to Demo Cafe via UPI Ref 123456789001'
```
