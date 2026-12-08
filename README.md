# Mesher Tob

Native iPhone and Android apps for [Hermes Agent](https://github.com/NousResearch/hermes-agent), the self-hosted AI agent from Nous Research. They connect to the Hermes web app on your own computer or server and open on **Bot Mode**: your bots from every machine you've added, each with its own chat.

- **iOS:** [`ios/`](ios/) (SwiftUI, iOS 17+). Beta on TestFlight: [join here](https://testflight.apple.com/join/wPPJMAUT).
- **Android:** [`android/`](android/) (Kotlin and Jetpack Compose, Android 8+).

The app is unofficial and not affiliated with Nous Research.

## Features

- **Bots across machines.** Add several Hermes machines; each shows its bots, group chats and a connection dot.
- **Bot Chat, side chats and group chats** with streaming replies, thinking, tool steps, approvals, photos and files.
- **Bot editor:** shape-and-colour icons (the same as Hermes Desktop), photos, AI portraits and pets, plus personality, model, skills, memory and routines.
- **Providers & models** per machine.
- **Vault & secure entry.** Hermes asks for passwords, API keys, logins and one-time codes in a masked box, and each machine's vault opens behind Face ID or fingerprint. Secrets go to your machine and are never stored on the phone.
- **Card confirmation.** Filling a saved card needs Face ID, fingerprint or PIN.
- **Voice.** Dictation, hands-free conversation and read-aloud.
- **Dark mode by default,** with light mode in Settings.

## Connecting a machine

Turn on web access on the Hermes machine, then add its address in the app under **Settings → Add a machine**. The full guide, with Hermes Desktop, terminal-only (SSH) and "ask Hermes" options, is in the app and at **[chishiki37.github.io/mesher-tob/setup.html](https://chishiki37.github.io/mesher-tob/setup.html)**.

The short version from a terminal:

```sh
hermes dashboard password                     # set the sign-in username and password
hermes webapp --host 0.0.0.0 --no-open        # same Wi-Fi: http://<machine's address>:9120
# or, encrypted from anywhere with Tailscale:
tailscale serve --bg 9120
hermes config set webapp.public_url https://NAME.TAILNET.ts.net
hermes webapp --no-open
```

Whoever signs in can run commands on that machine, so only connect machines you own.

## Building

**iOS:** open `ios/Hermes.xcodeproj` in Xcode 16 or later, set your own team under *Signing & Capabilities* and change the bundle identifier, then run. There are no third-party dependencies.

**Android:** open `android/` in Android Studio, let Gradle sync, then run. Or from a terminal: `cd android && ./gradlew assembleDebug`.

## Privacy

The apps talk only to the Hermes machines you add. They contain no analytics or tracking. See the [privacy policy](https://chishiki37.github.io/mesher-tob/).

## Repository layout

| Path | What |
| --- | --- |
| `ios/` | The iOS app (Xcode project) |
| `android/` | The Android app (Gradle project) |
| `index.html` | Privacy policy, served by GitHub Pages |
| `setup.html` | Setup guide, served by GitHub Pages |

## License

MIT. See [LICENSE](LICENSE).
