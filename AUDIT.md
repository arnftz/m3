# Code audit, 2 January 2027 (version 0.10.0)

Five agents and the lead Claude session read the code. The lead checked findings 1 to 20 against the code. The smaller ones are mostly as the agents reported them. Nothing was fixed, no tests were run, and the phone and its real records were not touched.

**Verdict:** healthy overall. Nothing found that corrupts records. Fix 1 to 4 first.

Tick a finding when it is fixed. Line numbers are from the audited version. App files are in `app/src/main/java/dev/m3/tracker/`.

## Must fix

- [ ] **1. The weekly backup can be skipped for weeks.** `TransactionScreen.kt:191`
  `backUpIfDue` runs only when the screen is created. If the app stays in memory, returning to it never checks.
  Fix: move the call into `LifecycleResumeEffect` (line 176), off the main thread.
- [ ] **2. Some payees' names are thrown away.** `AppAlerts.kt:58` (`notAName`)
  The filler words have no word boundary, so "Seema", "Yousuf" and "Acme" are rejected, as are payees given as a phone-number UPI ID. "You paid ₹45 to Seema Devi" is not recorded unless the SMS arrives.
  Fix: end the words with `\b` and allow digits followed by an `@`. Add a test.
- [ ] **3. A payment made from M³ can be counted twice.** `Ledger.kt:331`
  When the names differ, an alert matches only within 3 minutes of tapping Pay. A slower payment becomes a second expense.
  Fix: use the normal 15 minutes when either side is `M3_PAY`.
- [ ] **4. A card's opening balance gets the wrong sign.** `AccountSheets.kt:103`
  Typing the ₹12,000 owed saves +₹12,000, so Home leaves the debt out. "Set balance" is right (`balanceFromTyped`).
  Fix: for cards, label it "What you owe" and flip the sign when loading and saving.

## Should fix

- [ ] **5. App updates depend on one file on this PC.** `app/build.gradle.kts`
  Without `~/.android/debug.keystore`, updating means uninstalling, which deletes the data.
  Fix: copy the key somewhere safe (never into Git).
- [ ] **6. Some failed payments are saved as spending.** `AppAlerts.kt:26` (`rejected`)
  "Could not be completed", "couldn't complete", "cancelled" and "was not debited" are accepted. These wordings are guesses; no real failure alert has been seen.
  Fix: add them, with two tests. Leave out a bare "reversed", because that can be money coming back.
- [ ] **7. A scanned code with no amount can close too early.** `QuickAdd.kt:222` (`heard`)
  With no amount to compare, any other outgoing payment counts as the match, so the scanned one may never be recorded.
  Fix: close by itself only when `link.paise != null`. Do it together with 3.
- [ ] **8. Unticking part of a split bill does nothing.** `Outings.kt:261` (`OutingPicker`)
  Each category part is its own row, but `saveOuting` groups the whole bill if any part is ticked.
  Fix: tick and untick all rows of one bill together, also when a new group starts.
- [ ] **9. Repeats on a split bill uses only the owner's share.** `Recurring.kt:268`, `TransactionScreen.kt:438`
  For ₹30,000 rent split three ways it fills in ₹10,000, so the forecast on Home is too high.
  Fix: fill in the sum of `splitGroup`.
- [ ] **10. The eye button misses "Check balance".** `BalanceCheck.kt:117`
  It uses `formatInr`, and `TransactionScreen.kt` shows it outside `LocalBalancesHidden`.
  Fix: wrap it like the "owed" sheet, use `balanceText`, and hide the difference too.
- [ ] **11. Archiving a friend hides what is owed to them.** `Owed.kt:39` (`canBeOwed`)
  Home then counts their money as the owner's.
  Fix: delete `!archived &&`.
- [ ] **12. Home will get slower over the years.** `HomeScreen.kt:155`, `Recurring.kt`, `Balance.kt`
  It goes through the whole history after every change and after scrolling back up. Not timed on a phone.
  Fix: move the `remember`s out of the list item, compare dates before `repeatKey`, skip entries that don't touch the account, and compile the `counterpartyKey` regex once.
- [ ] **13. Two risky steps have no test.** `KotakSmsReceiver.kt:9`, `Ledger.kt:734` (`makeTransfer`)
  The first joins long SMS and builds the key that stops repeats. The second carries the outing over when two alerts become one transfer.
  Fix: one small test for each.
- [ ] **14. The handover notes run tests on the real phone.** `CLAUDE.md`, "Build and test"
  That stops M³, and it hears no payments until it is reopened.
  Fix: point to `scripts/emulator.sh`. Out of date as well: the average in Trends, no prompt for repeat payees, and the "next milestone" in `README.md`.

## Nice to have

- [ ] **15. The popup offers Cash and Savings as the bank account.** `PaymentCard.kt:196`
  A wrong tap sends later payments from that account there too. Fix: leave both out.
- [ ] **16. Editing can erase an account the SMS just filled in.** `TransactionSheets.kt:197` (`submit`)
  Fix: for captured payments, save the entry's current account.
- [ ] **17. Grouping a payment already in an outing starts an empty group.** `TransactionScreen.kt:290` (`pickForOuting`)
  Fix: open its outing instead.
- [ ] **18. Linking two alerts as a transfer can lose a note.** `Ledger.kt:734` (`makeTransfer`)
  Fix: use the second alert's `note` when the first has none.
- [ ] **19. A trick payment link can name two payees.** `UpiLink.kt:23`
  M³ shows the first, and a payment app might use the second. Not known to happen.
  Fix: refuse links that repeat `pa`, `pn`, `am` or `cu`.
- [ ] **20. Some code is no longer used.**
  `trendCategories`, `soFar`, `SoFar`, `Trend.average` and `Trend.from` in `Trends.kt`; `averagePerDay`, `daysTracked` and `firstDay` in `Insights.kt`; `deleteRecurring` in `Ledger.kt`; `Calendar` in `LedgerIcons.kt`.
  Fix: delete them and their tests, about 40 lines. Import history is about 100 more, and that is the owner's choice.

## Smaller findings

- [ ] Kotak811 may refuse a scanned code that starts with `UPI://` in capitals. Fix: `normalizeScheme()` at `QuickAdd.kt:244`.
- [ ] Editing a split with two parts in the same category can copy one part's description over the other's (`Ledger.kt:961`).
- [ ] Spending can show "More ₹0" after changing month (`SpendingScreen.kt:129`).
- [ ] A repeating transfer between the owner's own accounts is forecast as a bill (`Recurring.kt:91`).
- [ ] The same date format is written in `BalanceCheck.kt`, `Goals.kt` and `Owed.kt`, and `PaymentPrompt.kt` repeats `amountText` and `categoryText`.
- [ ] One failing test hides all the later ones (`LedgerUpgradeTest.onStart`).
- [ ] `setup-android.sh` doesn't fetch what the offline test build needs. Fix: add `:app:assembleDebugAndroidTest` at line 66. Not tried.
- [ ] `seed-demo.py` leaves old outings behind. Fix: add `outings` to its table list.
- [ ] `.gitignore` doesn't cover `m3-backup-*.zip`, `m3-export-*.csv`, `*.db` or the design HTML.

## Checked and found fine

- Migrations, restoring a backup (also when interrupted), deleting, unsplitting, and the sums in an outing.
- Transfers, refunds and split parts in the totals, budget alerts, and due dates at month ends.
- Matching one payment's SMS and app alerts, apart from finding 3.
- A web page can't record a payment that was not made, and the popup checks that it is changing the right entry.

## Not checked

- Real Google Pay wording, and how the payment apps treat unusual links.
- Some screen layouts were only skimmed.
- The popup, paying and scanning screens have almost no automated tests.
