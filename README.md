<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/hero-dark.svg">
  <source media="(prefers-color-scheme: light)" srcset="docs/assets/hero-light.svg">
  <img alt="Mera Paisa: who owes whom, in everyone's own currency" src="docs/assets/hero-light.svg" width="100%">
</picture>

<br>

[![Download APK](https://img.shields.io/github/v/release/Parth-KG/MeraPaisa?label=Download%20APK&color=E8A33D&labelColor=171C24&style=for-the-badge)](https://github.com/Parth-KG/MeraPaisa/releases/latest)

[![Android](https://img.shields.io/badge/android-7.0%2B-6FBF8B?style=flat-square&labelColor=171C24&logo=android&logoColor=white)](#build-from-source)
[![Kotlin](https://img.shields.io/badge/kotlin-100%25-E8A33D?style=flat-square&labelColor=171C24&logo=kotlin&logoColor=white)](#tech)
[![Compose](https://img.shields.io/badge/jetpack%20compose-Material%203-89B4FA?style=flat-square&labelColor=171C24)](#tech)
[![License](https://img.shields.io/badge/license-MIT-A2AAB6?style=flat-square&labelColor=171C24)](LICENSE)

<br>

<table>
<tr>
<td align="center" width="33%"><img src="docs/screenshots/balances.jpeg" width="235" alt="Balances screen in the Neel theme, navy on cool white. Overall, owed to you ₹13,505.50 and $1,050.25 on separate lines above a double rule, then four people: Asha owes you ₹1,200, you owe Bilal ₹40, Chaitanya owes you ₹12,345.50, Diego owes you $1,050.25. Add a person and Split an expense sit at the foot"><br><sub><b>Balances</b><br>one figure per currency, never summed</sub></td>
<td align="center" width="33%"><img src="docs/screenshots/split.jpeg" width="235" alt="Adjust the shares screen in the Diya theme, marigold on blue-grey, splitting ₹2,400 for dinner at Trishna four ways. Asha is locked at ₹800 and Bilal at ₹533.33; you take ₹533.34 and Chaitanya ₹533.33, and the shares add up to ₹2,400"><br><sub><b>Split</b><br>edit one share, the rest redistribute</sub></td>
<td align="center" width="33%"><img src="docs/screenshots/groups.jpeg" width="235" alt="Group screen for Goa, October in the Kamal theme, pine green with a lotus-pink accent: four members and three expenses. Who pays whom lists three payments to you of ₹4,500 each, from Asha, Bilal and Chaitanya, with fewest payments on. Where everyone stands shows you owed ₹13,500 and each of the other three owing ₹4,500"><br><sub><b>Groups</b><br>a trip, kept apart from your balances</sub></td>
</tr>
</table>

</div>

---

## Install

Grab the APK from the **[latest release](https://github.com/Parth-KG/MeraPaisa/releases/latest)** and open it on your phone. Android 7.0 or newer.

Android warns about installing outside the Play Store, which is expected for a directly distributed APK. You will need to allow installs from your browser or file manager once.

Every release since v3.0.0 lists the APK's SHA-256. Run `shasum -a 256` on the file if you would rather verify than trust.

> **Updating?** Install over the top. Every schema change ships with a tested migration, so an update carries your ledger forward. Uninstalling deletes it, so do not uninstall first.

## Why

Splitting an expense is easy. Remembering it three weeks later is not, and every app that solves it wants an account, a phone number, and a copy of who you owe money to.

Mera Paisa keeps all of that on your phone.

## Features

| | |
|---|---|
| **Per-person balances** | Each person has their own currency, picture and history |
| **Net position** | Where you stand overall, one line per currency, never added together |
| **Multi-currency** | ₹, $, €, £, ¥ with live rates from [Frankfurter](https://frankfurter.dev/). Balances stay in each person's currency and are never silently converted |
| **Expense splitting** | Equal or custom shares, with lock-on-edit redistribution |
| **Groups** | A trip or a flatshare: log who paid for what, equally or in shares you set, then settle everyone in at most *n* − 1 payments for *n* members. Kept apart from your personal balances, in its own currency, until you move your part into your ledger |
| **Settle up** | Square a balance after one confirmation; the closing entry stays in their history |
| **Paid by QR** | Show a QR to someone who owes you, and they scan it in their UPI app with the amount filled in. Reminders can attach the same QR as a picture. Nothing is recorded until you say they paid. Rupees only |
| **Move a debt** | Hand what one person owes onto someone else, for any amount, converted if they keep a different currency. It says where both of them will stand before you save, and taking it back later undoes both sides |
| **History** | Notes, timestamps, edit or delete any entry, reverse an entry and everything newer, take back a single move, or clear the history |
| **Export and summaries** | The whole ledger as CSV, or a plain-text summary of one person's balance |
| **Connecting** | Connect once with someone who uses Mera Paisa too, by a QR or a link that works once. What either of you records, changes or deletes counts on both phones at once, with a notification. Either of you can dispute an entry, and then it counts for neither until you settle it. Sealed on the phone, so the relay that passes it on can't read it |
| **Update links *(beta)*** | For someone you haven't connected with: send a link that records the mirror of your entries in their app, and compares before writing |
| **Reminders** | An editable message, optionally with the history attached |
| **Home screen widget** | Your net position and who owes what, in your chosen theme, and in its partner when the phone is in the other mode: Diya and Neel, Jamun and Gulab, Monsoon and Kansa, Kaapi and Khadi, Kamal and Tulsi |
| **App lock** | Your fingerprint, face or screen lock before the ledger opens, and again to turn the lock on or off. Nothing on the widget or in screenshots while it is locked |
| **In-app updates** | Checks GitHub for a newer release and installs it only if it is signed with the same key |
| **Accessible** | TalkBack reads every figure with its direction in words, and every screen works at large text and on a phone turned sideways |
| **Ten themes** | Diya, Jamun, Monsoon, Kaapi and Kamal by night, Tulsi, Khadi, Gulab, Kansa and Neel by day, with amounts and grey text at 7:1 in every one |
| **How it works** | A short tour on a first run, drawn from the app's own screens with arrows to their buttons, and again from Settings. After an update, one sheet says what changed |
| **Backup** | Everything in one file, profile photos included, saved when you like or every week to a folder you pick, with a preview before any restore. Android's own backup also copies your ledger, settings and profile photos to your Google account |

## Worth a closer look

> **Money is never a floating-point number**
> Amounts are whole minor units, paise or cents, not `Double`. `10.50` is `1050`, and it is still `10.50` after a hundred additions. Currencies with no minor unit in circulation, like the yen, are stored the same way, in hundredths, and whatever lands in them is whole: a conversion, a split or a share in yen comes out in whole yen.

> **The balance is not a stored number**
> There is no balance column to drift out of step with the history. A balance is the sum of that person's entries, derived on read, so the figure on screen and the entries behind it cannot disagree.

> **An update never changes what you are owed**
> The database has been through sixteen schema versions with thirteen hand-written migrations, each tested against a seeded database before release. There is no destructive fallback anywhere, so no update can wipe a ledger. The version that removed the stored balance column had to prove first that the entries summed to it, and wrote a reconciling entry where they did not.

> **Lock-on-edit redistribution**
> Change one person's share and that row locks, and the remaining unlocked rows split what is left. Leftover paise go to the first person rather than quietly disappearing. If the locked shares leave nothing that adds up, the screen says by how much and why, and the split cannot be saved until it does, because a split that does not add up records money nobody spent.

> **Settling a group in few payments**
> Inside a group, who paid whom for any single expense stops mattering once you only care about ending even. All that survives is each member's net position. If A owes B and B owes C the same amount, B is a pass-through and A can pay C directly. Matching the largest debtor against the largest creditor settles at least one member with every payment, so a group of *n* people never needs more than *n* minus 1 payments. That isn't always the absolute minimum, which is NP-hard to find in general, but it never goes above that bound. You can turn this off per group and keep every debt attached to the expense that created it. Either way, a group where everyone is even asks for no payments at all.

> **Two ledgers that can disagree, and say so**
> An update link carries a stable id per entry, so the receiving app can tell a new entry from an edited one from one the sender deleted. It shows you the differences and writes nothing you have not ticked. Additions are ticked for you; an edit or a deletion never is, because nothing about a link proves who sent it. The ids of entries you delete or clear are kept, so the other phone's next link cannot quietly bring them back: a cleared entry already counts in the opening balance, and a deleted one arrives unticked for you to decide.

> **Two phones, one record, and a relay that can't read it**
> Two people who both use Mera Paisa connect once, with a QR or a link that works once. From then on every change is sealed on the phone with XChaCha20-Poly1305 under a key only those two phones hold, signed with the writer's Ed25519 key, and padded to one of five sizes so its length says little. The relay is a small TypeScript Worker on Cloudflare's free plan with no runtime dependencies: it numbers what it is handed, passes it on, and deletes it within a day once both phones have it, or after 30 days at most. It never sees a name, an amount, a note or a currency. Nothing waits for the other person's yes. What one of you records counts on both phones at once, and the other can dispute it, which takes it out of both balances until whoever made it fixes or withdraws it, or the other accepts it after all. A moved debt counts for everyone in it or for nobody.

> **Simulated phones, before real ones**
> Two phones that each apply what arrives while both keep working offline can disagree in ways nobody thought of. So the rules are plain functions with no database or network in them, and a simulator runs three phones through hundreds of thousands of random histories, with a relay that repeats, delays and loses messages and phones that die between any two steps. After every step it checks that both phones agree, that a tap leaves the ledger as it would be with nobody connected, that nothing disputed counts, and that a move is everywhere or nowhere. Each rule was then broken on purpose, one at a time, to see that the tests notice.

> **No account, and nothing sent until you connect**
> Data lives in Room on the device and rides Android's own backup to your Google account, which is a system feature rather than anything of ours. Reinstall on a new phone that uses the same Google account and it is there. There is no account to create. Until you connect with someone, exactly three things leave the phone: that system backup, links and messages you choose to send, and requests to Frankfurter for an exchange rate and GitHub for an update check. Before the first connection no keys are made, Firebase isn't started and nothing is scheduled. Connecting adds two: sealed updates through the relay, which can see that two phones are connected, when they exchange updates, roughly how big each one is and the phone's internet address (used only to stop misuse, and not kept), and a wake through Google's Firebase Cloud Messaging, which sees that a notification was sent but never what it says. No names, no notes, no analytics, no crash reporting. A QR adds nothing to that list: it is drawn on the phone, and the other person's UPI app does the paying, after their PIN. The app's own manifest asks for `INTERNET` for those requests, `POST_NOTIFICATIONS`, asked for only once you have connected, and `REQUEST_INSTALL_PACKAGES` so the updater can hand a checked APK to Android's installer; the AndroidX and Firebase libraries add their standard ones, such as `USE_BIOMETRIC` for the app lock and WorkManager's `WAKE_LOCK` and `RECEIVE_BOOT_COMPLETED` for the weekly backup. Not contacts, not storage, not location. The QR needs no permission either.

<details>
<summary><b>How each part works</b></summary>

<br>

### Balances

Add people with names, pictures and a currency; a new person starts in the currency you used last. Tap a name to open the numpad, type the amount, add a note if you want one, and say which way it went: **You paid for them** or **They paid for you**. The top of the list shows where you stand overall, a line per currency, closed with a double rule. Long-press a name for everything else: settle up, a reminder, a summary, an update link, moving the debt, editing or deleting them.

### Active, Even, and settling up

**Active** is everyone who owes you or whom you owe. **Even** is everyone at exactly zero: someone you have just added, someone who has paid you back, someone you settled up with. Nobody is moved by hand. A person sits where their balance puts them, and moves the moment it changes; the tab follows whoever you are typing an amount for. **Settle up** says the amount it will record and asks first, then records a closing entry for exactly what is outstanding, which takes them to Even. That entry is real history and stays. Record anything for them later and they are back on Active.

### Multi-currency

Each person has their own currency and balances stay in it. Your net position is reported per currency and never summed across them: a rate is a guess about a day, and folding ₹ and $ together would report a number nobody owes. When a split or a moved debt crosses currencies, amounts convert through Frankfurter at the day's rate, fetched once and reused while you work, and are recorded in each recipient's own currency. Changing someone's currency can rewrite their whole history at that rate, or just relabel it; the first is irreversible, and the dialog says so.

### Splitting an expense

1. Tap **Split an expense**, enter the total, and pick the currency.
2. Choose people, including yourself if you are part of it.
3. If someone is not in your ledger yet, tap **Add a person** in the picker, then tap their name to bring them in.
4. Adjust the shares. Equal by default. Editing a row locks it and redistributes the rest, and the padlock toggles that by hand.
5. An optional note attaches to every entry the split creates.

### Groups

A group is a trip, a flatshare, a dinner: anywhere several people keep paying on each other's behalf. You are always a member, because a trip you are not part of is somebody else's ledger. A group is its own ledger in its own currency: nothing in it changes anyone's balance on Active or Even until you move it there, and settling someone there leaves their groups alone. Anyone can join a group, whatever currency their own balance is kept in, and **Add a new person** at the end of the list in New group and Edit group adds someone to your ledger without leaving the sheet, ticked and ready.

Log an expense with a description, an amount and who paid. Shares are equal by default and split so the parts always add back to the whole, since paise cannot be divided three ways. **Adjust the shares** sets them yourself, as Split an expense does on Balances: type a share and the unlocked ones take up the difference. Long-press an expense to edit it; its shares stay as they were unless you change the amount or who shares it. Each member's position is what they paid out less what they were assigned, so a group always nets to zero.

**Settle up** turns those positions into a list of payments, and records each one when it happens, for the amount that was really paid: part of it leaves the rest to pay, and more than it turns the difference the other way. **Record another payment** is for one the list never had, between any two members, even when everyone is even. Either way, a line says where the two of them will stand before you save, and the group then shows who paid whom.

**Edit group** renames it, brings more people in, or takes out someone nothing in the group involves; someone who joins late owes nothing for what was spent before. A finished trip can be archived from its menu: it moves to a section at the bottom of the Groups tab and still opens. Deleting an expense or a group asks first, and touches nothing outside the group. Deleting a member hands their share of everyone else's expenses to whoever paid, so the group still adds up.

**Move to your ledger**, on your own row, takes your part of a group onto Balances: one entry for each payment of yours that Settle up shows, at today's rate for anyone kept in another currency. So it follows the group's switch: with fewest payments on, it moves the plan's payments to and from you, which can name someone you never shared a cost with; with it off, it moves the debts as they arose, pair by pair. It is there whenever Settle up lists a payment of yours, even when you are even overall. Your part of the group comes to even, and what the others owe each other stays in the group. It asks first, offers Undo, and a later move takes only what is new.

### History, corrections and rollback

Every person has a log, grouped by day. Tap an entry to correct its amount or note, or delete it after a confirmation, because a mistyped figure does not have to live in the history forever. **Reverse entries** is the bulk version: the undo arrow beside an entry names the amount and adds one entry that cancels it and everything newer, rather than deleting rows, so the correction stays visible as a correction.

A moved debt is one event on two people, so undoing one side undoes the other. The arrow beside a move offers **Take back the move**: with newer entries after it, you choose between just the move and the move with everything after it. Either way the other person gets only that move back, by the amount recorded on their side, and nothing else of theirs changes. The confirm names them and the amount first. A debt they have passed on since stays where it went. **Delete** removes a move from both histories, as if it never happened, and editing one changes only its note. If the other side is gone, because that history was cleared or the person deleted, the move acts like any other entry and the confirm says so.

**Clear history** asks first and carries the balance across as an opening balance, so what you are owed never changes, and an update link sent afterwards does not send the other phone what it already has.

### Schema changes and updates

Room's escape hatch for a changed schema is to drop the database and rebuild it. That is disabled here. Every migration is written by hand and tested by creating a database at the old version, seeding it with rows in the old shape, running the real migration and asserting on the result, including that the resulting schema is exactly what Room expects. A subtly wrong migration fails a test rather than a phone. The full chain is tested end to end as well, because a set of passing pairs proves nothing about the sequence a real upgrade runs.

The interesting one is version 4, which removed the stored balance column. Dropping it is only safe if the entries already sum to it, and in real ledgers they sometimes did not, because early versions wrote balances without logging an entry. So the migration compares each person's rows against their stored balance first and writes a single reconciling entry for any difference, dated before their earliest entry. Nobody's balance moved. That is also why there is no balance column now: the two numbers could disagree, so one of them had to go.

### Export, summaries and update links

**Export as CSV**, in Settings, writes the whole ledger to CSV and hands it to the share sheet. **Share a summary** sends one person's position and recent activity as plain text, with the running balance after each entry, ready to paste into a chat.

An **update link** is different: it carries your entries so their app can record the mirror, and both ledgers end up agreeing. The payload rides in the URL fragment, which is never sent to a server, so the page hosting the link cannot see anything. A link is unauthenticated by nature, so the import screen shows exactly what it will write and never applies anything without a tap.

### Connecting with someone

Long-press someone and choose **Connect with Asha**, then show them a QR or send a link; either works once, the QR for 10 minutes. Their phone asks who you are in their ledger before anything is shared. The first time, the two histories are compared: an entry you both have counts once, and one only one of you had counts on both phones from then on. Where your balances already agree, nothing is added, and what only one of you has stays on that phone.

After that, what either of you records, changes or deletes counts on both phones at once, and the other phone shows a notification saying what changed, with a **Dispute** button. A disputed entry is struck out of both balances and says why, until whoever made it fixes or withdraws it, or the other person stops disputing it. While a change or a delete is disputed, what was there before counts. With the app lock on, a notification says only that there is an update, never who it is from or how much. **Remove connection** ends it for both: each keeps their ledger as it is, and anything still disputed becomes each person's own to count or delete. **What leaves this phone**, in Settings, says exactly what the relay and Google can see.

### Reminders

Long-press a name and choose **Send a reminder**. An editable message appears with the exact amount in it, and you can attach the history. It goes out through Android's share sheet, so anything that accepts text works. With your own UPI ID set, a reminder to someone in rupees who owes you can attach your QR for the amount as a picture, which is on each time the sheet opens. The picture carries the amount and your UPI ID under the code, and a line under your message says to scan it or to pay your UPI ID. WhatsApp sends the text as the picture's caption; an app that keeps only the picture still has the amount and the UPI ID on it. Turn it off and your message goes alone. With no UPI ID yet, the sheet offers **Add your UPI ID to attach a QR** in its place, and comes back with the QR on.

### Paid by QR

UPI is rupees only, so this is for people kept in INR. Set your own UPI ID in Settings, under **UPI**, or the first time you use Show QR; tapping it shows it as a QR with no amount, which is what anyone scanning it would pay. Anyone who sets it before you would collect what your reminders and your QR ask for, so setting or changing it always asks for your fingerprint, face or screen lock, whether the app lock is on or not.

**Show QR to pay you**, in the menu of anyone who owes you rupees, draws a QR to your UPI ID for what they owe; with no UPI ID yet, it asks for one first. They scan it with their own UPI app, which opens with the amount filled in and asks for their PIN. Mera Paisa never sees a PIN and never pays or records anything by itself: **Record** writes the full amount as an entry marked "by UPI", and **Not yet** closes the sheet and records nothing. A part payment goes in with Settle up, as before.

Why a QR and not a link: on a real phone, Google Pay and Paytm refused a payment that another app opened, or that came from a link tapped in a chat, even for ₹1. A QR scanned inside the UPI app, from the screen or from a saved picture, paid. So Mera Paisa never opens a UPI app at all.

### Themes

Ten, dark then light: **Diya**, **Jamun**, **Monsoon**, **Kaapi** and **Kamal**, then **Tulsi**, **Khadi**, **Gulab**, **Kansa** and **Neel**. Settings, **Theme** opens your own balances drawn in whichever theme you tap, and nothing changes until you tap **Use**. Each sets every colour it uses, down to its key colour, its dividers, its button edges and the text on its buttons. Amounts and grey text reach 7:1 against the page and against a highlighted row, past the WCAG AAA line, everything else clears 4.5:1, and the edges of fields, buttons and switches reach 3:1; tests enforce it rather than an eye. Direction is written as well as coloured: what you owe carries a real minus sign, what you are owed carries none, and the words beside each figure say which way it runs, so telling green from red is never the only way to read a balance.

Some start from palettes other people made, all under the MIT licence: Monsoon is [Catppuccin](https://github.com/catppuccin/catppuccin) Mocha, Khadi is [Flexoki](https://stephango.com/flexoki)'s light scheme by Steph Ango, and Jamun is [Pastelón de Amarillos](https://github.com/sonofmartinus/pastelon-de-amarillos-tinted-theme) by Richard Martinez. Gulab takes its colours from the [traditional colours of Japan](https://nipponcolors.com/). Where a theme departs from its source, it is to reach those contrast figures.

### Backup and restore

Android's own backup carries the database, settings and profile photos to your Google account. That is a system feature, not something Mera Paisa runs. There is also a backup you control, under **Back up and restore** in Settings: **Save a backup** writes everything to one file, profile photos included, and **Restore from a file** reads it back, either adding what is missing (and a photo for anyone here who has none) or replacing everything. **Choose a folder** and it saves one there every week, keeping the last 12. Adding what is missing matches entries by their own id, so an entry you edited since the backup is not brought back beside its edit, and a cleared history does not take its old entries again. A restore is previewed before it runs, and the whole thing is one database transaction, so a failure changes nothing.

### A first run, and after an update

The first time Mera Paisa opens, after the app lock if there is one, it starts with the ten themes, each a small preview of a person's row drawn in that theme, in the dark and light pairs the widget uses; a tap uses one at once, and the pages after it follow. Then a few pages show where everything is: Balances, the keypad, a person's menu, connecting with someone, a split and a group. Each is drawn by the app's own components with a sample ledger, so it matches the theme in use and the phone's text size, and arrows point at the buttons that matter. Each arrow finds its button by a name the component itself carries, so the arrows follow any layout and a test fails if one would point at nothing. The last page offers the app lock, your UPI ID and a folder for weekly backups, each optional. **How Mera Paisa works**, in Settings, shows it again.

After an update, the first open shows one sheet saying what changed, once; after several skipped updates, what matters across them. A phone that already has a ledger gets that sheet, never the walkthrough. One saved number decides it, the newest version shown, and it travels in Android's own backup with your settings, so a new phone restored with its ledger is not treated as new.

</details>

## Tech

Kotlin and Jetpack Compose with Material 3. Room for storage, with exported schemas and hand-written migrations. DataStore for preferences. Glance for the widget. WorkManager for the weekly backup and for sending and fetching updates. Coil for pictures. Tink for the encryption and Firebase Cloud Messaging to wake a phone, both asleep until the first connection. No dependency injection framework and no navigation library: screens switch on state.

The relay, in `relay/`, is TypeScript on Cloudflare Workers with a D1 database, and has no runtime dependencies. It holds each phone's public signing key and how to wake it, which phones share a connection, one-time invitations while they last, and the sealed messages until they are delivered. Nothing in it names a person or says an amount.

Type is Anek Latin by Ek Type for amounts and titles and Figtree for everything else, shipped as static subset instances because API 24 and 25 ignore variable font axes.

1,091 tests on the JVM covering the rules two connected phones follow, the simulated phones, matching two histories, the sealed messages, money arithmetic, settle-up, where a payment or a moved debt leaves both people, what undoing half of a move does to the other, moving a group to your ledger, group pairs and shares, whole yen, Merge by entry id, per-currency totals, amount formatting, CSV, summaries, the share codec, exchange-rate replies, backups with photos and the UPI mark, UPI links, QR codes, reminders with a QR, theme contrast, the walkthrough's arrows and what's new after an update, and 482 instrumentation tests covering the connection's rules on a real database and its keys in the Keystore, every migration, the full migration chain, the settle, rollback, edit, delete, reconcile, move-debt, take-back, backup-photo, group-edit, group-payment, archive and move-to-ledger paths against a real database, the QR picture a reminder sends, and every walkthrough arrow at normal and double type.

## Repository structure

```
app/                        the one Android module
  build.gradle.kts          SDK levels, the debug, release and check builds, dependencies
  proguard-rules.pro        R8 rules for the release and check builds
  schemas/                  Room's exported schema for each database version, read by the migration tests
  src/main/                 the app: Kotlin under java/com/kg/merapaisa, resources under res
  src/check/                the check build's name on the launcher
  src/test/                 JVM tests
  src/androidTest/          device tests: migrations, database paths, screens, the screenshot gallery
docs/                       served by GitHub Pages at parth-kg.github.io/MeraPaisa
  BACKUP.md                 the two backup formats and what each can restore
  RELEASE.md                signing, the check build and releasing
  SHARE_LINKS.md            how update links travel, and the hosting they need
  s/                        the page an update link opens when the app is not installed
  .well-known/              the source copy of assetlinks.json for App Links
  assets/, screenshots/     the pictures in this README
gradle/                     the wrapper, the version catalog and the JDK the Gradle daemon runs on
scripts/
  ui-lint.sh                checks the UI rules: no em dashes, emoji, raw sizes or colours, vague buttons
  run-gallery.sh            screenshots every case in every theme on a connected phone
  build-fonts.sh            rebuilds the bundled font subsets
third_party/                licences for the fonts, the palettes some themes start from, and the QR code generator
relay/                      the relay connected phones talk through: a Cloudflare Worker, its D1 migrations and its tests
settings.gradle.kts         the project, its one module and where dependencies come from
```

## Build from source

You need Android Studio, which brings a JDK and the Android SDK with it, or a JDK 21 and the Android SDK on their own. The versions come from the build files:

| | |
|---|---|
| JDK for the Gradle daemon | 21 (`gradle/gradle-daemon-jvm.properties`) |
| Bytecode | Java 17 |
| Gradle | 9.4.1, through the wrapper |
| Android Gradle Plugin | 8.13.0 |
| Kotlin | 2.1.21 |
| Compile and target SDK | 36 |
| Minimum SDK | 24, Android 7.0 |

Gradle finds the SDK through the `ANDROID_HOME` environment variable, or through `sdk.dir` in a `local.properties` file at the root of the repository. Android Studio writes that file for you. It belongs to your machine and is never committed.

```sh
git clone https://github.com/Parth-KG/MeraPaisa.git
cd MeraPaisa
export ANDROID_HOME=~/Library/Android/sdk   # where Android Studio puts it on a Mac
./gradlew assembleDebug
./gradlew testDebugUnitTest
./gradlew assembleDebugAndroidTest
bash scripts/ui-lint.sh
```

In order: build the debug app, run the JVM tests, build the device tests without running them, and check the UI rules, which prints nothing when they hold.

The APK lands in `app/build/outputs/apk/debug/`. Debug builds install as `com.kg.merapaisa.debug`, alongside a release build rather than replacing it, so testing cannot put a real ledger at risk. Release signing is described in [docs/RELEASE.md](docs/RELEASE.md).

To run the device tests, connect a phone or start an emulator, then:

```sh
./gradlew connectedDebugAndroidTest
```

Gradle's connected task uninstalls the debug app when it finishes, and its data goes with it. Run `./gradlew installDebug` before using the debug app again. `scripts/run-gallery.sh` runs its tests through `am instrument` for that reason.

## Status

Working and in daily use. Built for me and a few friends, so the roadmap is whatever annoys us next.

## License

MIT. See [LICENSE](LICENSE). The fonts (SIL Open Font License), the Catppuccin, Flexoki and Pastelón de Amarillos palettes (MIT) and Nayuki's [QR Code generator](https://github.com/nayuki/QR-Code-generator) (MIT), whose Java source is vendored unchanged under `app/src/main/java/io/nayuki`, keep their own licences, in [third_party](third_party).
