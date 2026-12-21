# Releasing Mera Paisa

This app is sideloaded to a few phones rather than shipped through the Play Store, which
makes the signing key more important than it would otherwise be, not less.

## Why the signing key matters

Android identifies an app by its package name **and** the key it was signed with. Two APKs
with the same package name but different keys are, as far as the system is concerned,
different apps that happen to collide.

That has one practical consequence, and it is the whole reason this file exists:

> If you rebuild with a different key, your friends cannot install the update over the old
> app. They have to uninstall first, and uninstalling deletes the app's data directory,
> which is where the ledger lives. Everything they are owed goes with it.

So: create a key once, keep it safe, and sign every build with it. Debug builds are signed
with the auto-generated debug key, which is per-machine and not stable. Never hand those out
as a release.

## Creating a keystore

Once, and then never again:

```sh
keytool -genkeypair -v \
  -keystore mera-paisa.jks \
  -alias mera-paisa \
  -keyalg RSA -keysize 4096 \
  -validity 10000
```

Keep the file **outside** the repository. `.gitignore` already excludes `*.jks`, `*.keystore`
and `keystore.properties`, but the safest place is somewhere the repo cannot reach at all.

Back it up somewhere you will still have in five years: a password manager's file vault, an
encrypted drive, wherever your other irreplaceable files live. There is no recovery: lose the
keystore or forget its password and the only way to ship another build is to uninstall the app
from every phone it is on.

## Wiring it into the build

Put the credentials in a `keystore.properties` file next to the repo (not in it):

```properties
storeFile=/absolute/path/to/mera-paisa.jks
storePassword=…
keyAlias=mera-paisa
keyPassword=…
```

Then add a signing config to `app/build.gradle.kts`. It reads the file if present and falls
back to an unsigned build if not, so a fresh clone still builds:

```kotlin
val keystoreProperties = Properties().apply {
    val file = rootProject.file("../keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    signingConfigs {
        if (keystoreProperties.isNotEmpty()) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            // …existing minify settings…
        }
    }
}
```

No signing config is committed here on purpose.

## What's new, before the version bump

The first open after an update shows a sheet saying what changed. Its words are written at every
release, in `app/src/main/java/com/kg/merapaisa/ui/whatsnew/WhatsNewLines.kt`: two to four plain
sentences about what changed for the person using the app, the most important first, because after
skipped updates the sheet takes each version's first line before anyone's second. A release with
nothing worth telling gets an entry with no lines, and then shows nothing.

Write them before bumping `versionCode`. After the bump, `./gradlew testDebugUnitTest` fails
(`WhatsNewLinesTest`) until the new version has its entry, so a release can't ship with none.

## The relay, for a release that connects phones

The release build talks to `relay.merapaisa.workers.dev`. The debug and check builds talk to
`relay-dev`, which has a database of its own, so trying a build never touches the relay friends use.
Everything below runs in `relay/`.

The relay was made once, for v4.0.0 (21 Dec 2026), and friends' phones use it now. These are the steps, in
case it ever has to be made again:

1. `npx wrangler d1 create relay`, and put the id it prints into `wrangler.jsonc`, under
   `env.production`.
2. `npx wrangler d1 migrations apply relay --env production --remote`.
3. `npm run deploy:production`.
4. The key that lets it wake phones: a Google service account that may only send messages, as
   `FCM_KEY`. Put it in from your own Terminal, `npx wrangler secret put FCM_KEY --env production <
   key.json`, then delete the file. It never goes in a chat, in git or in this folder.

A later release does only what changed: new migrations with step 2, new code with step 3, and
`npm test` first either way. After changing what a request does, `npm run measure` puts a
measuring build on `relay-dev` and prints the CPU time of about 2,000 requests. The free plan stops
a request at 10 ms, so the largest has to stay at 8 ms or less.

The app finds Firebase through `local-files/google-services.json`, the project's settings file,
which stays out of git. A release build stops if it is missing or doesn't name `com.kg.merapaisa`.

## A pre-release

The app's updater offers only GitHub's latest release and skips pre-releases. A version published as
a pre-release reaches only whoever installs it by hand, and everyone else is offered the release
after it.

## Building

```sh
./gradlew :app:assembleRelease
```

The APK lands in `app/build/outputs/apk/release/`.

Release builds run R8 with `isMinifyEnabled` and `isShrinkResources` on, which makes the
release APK a fraction of the debug build's size. Shrinking can remove something that only reflection
was keeping alive, so the shrunk code has to be opened on a phone before anyone gets it. If something
is missing, add a `-keep` rule to `app/proguard-rules.pro`.

## Checking a build on your own phone

**Never install a build over the release app, `com.kg.merapaisa`, on a phone you use.** It holds a
real ledger. A build that misbehaves, or a mistaken uninstall to get past a signing clash, takes that
ledger with it. Two builds install beside it instead, each under its own package:

- **The debug app**, `com.kg.merapaisa.debug`, from `./gradlew :app:assembleDebug`. Walk every flow
  the release changes in it, at the largest font as well as the normal one.
- **The check build**, `com.kg.merapaisa.check`, from `./gradlew :app:assembleCheck`. It is the
  release build's code under the same R8 rules, signed with the debug key and named "Mera Paisa
  check" on the launcher. Install it, open it, add a person, record an amount both ways, split
  something, make a group, open the share sheet, write a backup, change the theme and look at the
  widget. Then uninstall it, with its data.

The check build is not the signed release APK byte for byte, only the same code shrunk the same way.
The signed APK itself goes to friends, and nowhere near the phone the checks ran on.

## Upgrading a friend's phone

With a stable key it is just `adb install -r app-release.apk`, or sending them the APK. The
ledger survives, because it is the same app.

If you ever *do* have to change keys, get everyone to export their ledger to CSV first
(the share button in the top bar). It will not restore automatically, but at least the
numbers exist somewhere.
