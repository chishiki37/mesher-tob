# Changes

## Build 11

- Both apps offer an optional lock in Settings → Privacy. Opening the app or returning from the background requires device authentication when enabled.
- Signing out clears the machine’s local bot details, chat previews and cached artifacts. Signing in again replaces the local cache. Remote chats and files remain on the machine.
- In the Skills Hub, choose one or more bots before adding a skill. Bots that already have it are marked and skipped.

## Build 10

- Both apps now default to HTTPS. Previously saved HTTP connections need explicit approval and sign-in again.
- Vault and card use require a device lock. Request bodies and transcript diagnostics have been removed.
- Both apps refresh credentials for REST requests and retry eligible reads once. Concurrent reconnects are coalesced and group pagination is bounded.
- Both apps support Markdown editing and sandboxed HTML previews from PR #1. Both apps include a persistent browser with approval for each step and a results review before sending to Hermes.
- Voice cancellation no longer submits partial recognition on errors. Android limits image decoding and pauses background polling.
- Android release builds use production signing settings when supplied and otherwise remain unsigned.
