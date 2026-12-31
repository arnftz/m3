# M³

M³ is an Android ledger for personal INR transactions. It records supported Kotak UPI debit and credit alerts on-device and remembers category and account choices for future payments. You can also add payments and transfers manually.

The current build is a working prototype. Its next milestone is categorizing a captured expense from an Android notification while staying in the app you were already using.

## Build

On Linux with a JDK, run `bash scripts/setup-android.sh`. It downloads the Android tools and Gradle into the project’s ignored `.android-dev/` directory and builds the debug APK. The first build needs internet access.

See [CLAUDE.md](CLAUDE.md) for the project handover, the Android test commands, and the capture and categorization plan.
