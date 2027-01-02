"""Fills M³ on the emulator with invented payments, relative to today. Called by emulator.sh; refuses real phones."""
import datetime as dt
import os
import random
import sqlite3
import subprocess
import sys
import tempfile

adb, serial = sys.argv[1:3]
day_shown = sys.argv[3] if len(sys.argv) > 3 and sys.argv[3] else None  # another day to treat as today
PACKAGE = "dev.m3.tracker"
DATABASE = f"/data/data/{PACKAGE}/databases/ledger.db"


def device(*command, **options):
    return subprocess.run([adb, "-s", serial, *command], check=True, stdout=subprocess.PIPE, **options).stdout


if not serial.startswith("emulator-") or b"1" not in device("shell", "getprop ro.kernel.qemu; getprop ro.boot.qemu"):
    sys.exit("This only runs on an emulator.")

# The app creates the database itself, so the tables always match the installed version.
device("shell", f"am start -W -n {PACKAGE}/.MainActivity && sleep 4 && am force-stop {PACKAGE}")

today = dt.date.fromisoformat(day_shown) if day_shown else dt.date.today()
first = (today.replace(day=1) - dt.timedelta(days=100)).replace(day=1)
rng = random.Random(3)
now = dt.datetime.combine(today, dt.time(21)) if day_shown else dt.datetime.now()


def millis(day, hour, minute=0):
    # Never in the future, even just after midnight.
    return int(min(dt.datetime.combine(day, dt.time(hour, minute)), now - dt.timedelta(minutes=1)).timestamp() * 1000)


with tempfile.TemporaryDirectory() as folder:
    path = os.path.join(folder, "ledger.db")
    for suffix in ("", "-wal", "-shm"):
        copy = subprocess.run([adb, "-s", serial, "exec-out", "run-as", PACKAGE, "cat", DATABASE + suffix],
                              stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        if copy.returncode == 0 and copy.stdout and not copy.stdout.startswith(b"cat:"):
            with open(path + suffix, "wb") as file:
                file.write(copy.stdout)
    db = sqlite3.connect(path)
    db.execute("PRAGMA foreign_keys = OFF")
    tables = {row[0] for row in db.execute("SELECT name FROM sqlite_master WHERE type = 'table'")}
    for table in ("receipts", "sms_sources", "payee_accounts", "kotak_accounts", "categories", "balance_checks",
                  "budgets", "recurring", "entries", "accounts"):
        if table in tables:
            db.execute(f"DELETE FROM {table}")

    def account(name, kind, opening=None):
        return db.execute("INSERT INTO accounts (name, type, opening_paise, opening_date) VALUES (?, ?, ?, ?)",
                          (name, kind, opening, first.isoformat() if opening is not None else None)).lastrowid

    bank = account("Kotak", "BANK", 4_500_000)
    cash = account("Cash", "CASH", 200_000)
    savings = account("Goa trip", "SAVINGS")
    friend = account("Demo Friend", "DEBT")
    lenders = [account(name, "DEBT") for name in ("Demo Rahul", "Demo Meera", "Demo Kabir")]
    db.execute("INSERT INTO kotak_accounts VALUES ('1234', ?)", (bank,))
    count = 0

    def entry(day, rupees, party, category="", sub="", direction="EXPENSE", source=bank, target=None, note="", hour=None, sms=True):
        global count
        if day > today or day < first:
            return
        count += 1
        time = millis(day, hour if hour is not None else rng.randint(9, 21), rng.randint(0, 59))
        paise = round(rupees * 100)
        row = db.execute(
            """INSERT INTO entries (paise, direction, party, category, subcategory, time, account_id, destination_id, note)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            (paise, direction, party, category, sub, time, source, target, note)).lastrowid
        if sms and source != cash:
            alert = "INCOME" if direction == "INCOME" else "EXPENSE"
            reference = f"{900000000000 + count}"
            db.execute(
                """INSERT INTO sms_sources (sms_key, entry_id, reference, suffix, direction, received_at, paise)
                   VALUES (?, ?, ?, '1234', ?, ?, ?)""", (f"kotak:{alert}:{reference}", row, reference, alert, time, paise))
        if category:
            db.execute("INSERT OR REPLACE INTO categories (party, direction, category, subcategory) VALUES (?, ?, ?, ?)",
                       (party.lower(), direction, category, sub))
        return row

    month = first
    while month <= today:
        entry(month, 32_000, "DEMO COLLEGE STIPEND", "💰 Salary", direction="INCOME", hour=8)
        entry(month.replace(day=2), 8_500, "DEMO LANDLORD", "🧰 Utilities", "Hostel Room", note="Rent", hour=10)
        entry(month.replace(day=5), 2_000, "DEMO SAVER", direction="TRANSFER", target=savings, note="Goa trip")
        entry(month.replace(day=12), 299, "DEMO MOBILE", "🧰 Utilities", "Phone Recharge")
        entry(month.replace(day=28), 1_200, "DEMO GYM", "🧘🏼 Health", "Gym Trainer")
        month = (month + dt.timedelta(days=32)).replace(day=1)
    shops = [("DEMO CAFE", "🍜 Food", "Eating out", 80, 450), ("DEMO MART", "🍜 Food", "Groceries", 150, 1200),
             ("DEMO AUTO", "🚖 Transport", "Cab/Auto/Bike", 40, 180), ("DEMO METRO", "🚖 Transport", "Metro", 20, 60),
             ("DEMO CINEMA", "👬🏻 Social Life", "Movies", 200, 600), ("DEMO WEAR", "🧥 Apparel", "Fashion", 500, 2200),
             ("DEMO PHARMACY", "🧘🏼 Health", "Medical", 60, 500)]
    day = first
    while day <= today:
        for _ in range(rng.choice([0, 1, 1, 2, 3])):
            party, category, sub, low, high = rng.choices(shops, [9, 5, 7, 5, 2, 1, 1])[0]
            entry(day, rng.randint(low, high), party, category, sub, source=cash if rng.random() < 0.15 else bank)
        day += dt.timedelta(days=1)
    entry(today - dt.timedelta(days=24), 2_400, "DEMO SHOES", "🧥 Apparel", "Fashion")
    entry(today - dt.timedelta(days=9), 2_400, "DEMO SHOES", direction="INCOME")
    entry(today - dt.timedelta(days=6), 1_200, "DEMO DINER", "🍜 Food", "Eating out", note="Birthday dinner")
    entry(today - dt.timedelta(days=4), 600, "DEMO FRIEND", direction="TRANSFER", target=friend)
    # Money held for friends. It is in the bank, but it is not the owner's.
    for lender, back, rupees in zip(lenders, (16, 12, 5), (15_000, 7_500, 3_200)):
        entry(today - dt.timedelta(days=back), rupees, "", direction="TRANSFER", source=lender, target=bank, sms=False)
    # A bill split with friends. Two have paid their part back, one of them only some of it.
    bill = entry(today, 650, "DEMO BISTRO", "🍜 Food", "Eating out", note="Demo outing")
    for name, paid in (("Ravi", 800), ("Ritu", 500), ("Kabir", 0)):
        person = account(name, "DEBT")
        part = entry(today, 800, "DEMO BISTRO", direction="TRANSFER", target=person, sms=False)
        db.execute("UPDATE entries SET split_of = ?, time = (SELECT time FROM entries WHERE id = ?) WHERE id = ?", (bill, bill, part))
        if paid:
            entry(today, paid, f"DEMO {name.upper()}", direction="TRANSFER", source=person, target=bank, note=f"{name.lower()} share")
    entry(today, 180, "DEMO CAFE", "🍜 Food", "Eating out")
    entry(today, 75, "DEMO NEW STALL")
    db.executemany("INSERT INTO budgets VALUES (?, ?)", [("", 25_000_00), ("🍜 Food", 7_000_00), ("🚖 Transport", 1_500_00),
                                                        ("👬🏻 Social Life", 400_00), ("🧘🏼 Health", 3_000_00)])
    db.execute("INSERT INTO recurring (party, title, paise, every, anchor) VALUES ('demo gym', 'Gym', 120000, 'MONTH', ?)",
               (first.replace(day=28).isoformat(),))
    db.commit()
    db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
    db.execute("PRAGMA journal_mode = DELETE")
    problems = db.execute("PRAGMA foreign_key_check").fetchall()
    db.close()
    assert not problems, problems

    with open(path, "rb") as file:
        data = file.read()
    device("push", path, "/data/local/tmp/m3-seed.db")
    device("shell", f"chmod 644 /data/local/tmp/m3-seed.db && run-as {PACKAGE} sh -c "
                    f"'rm -f {DATABASE}-wal {DATABASE}-shm {DATABASE}-journal; cp /data/local/tmp/m3-seed.db {DATABASE}'"
                    " && rm /data/local/tmp/m3-seed.db")
print(f"Seeded {count} payments from {first} to {today}.")
