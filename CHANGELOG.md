# Changes

## Unreleased

- Both apps now default to HTTPS. Previously saved HTTP connections need explicit approval and sign-in again.
- Vault and card use require a device lock. Request bodies and transcript diagnostics have been removed.
- Both apps refresh credentials for REST requests and retry eligible reads once. Concurrent reconnects are coalesced and group pagination is bounded.
- Both apps support Markdown editing and sandboxed HTML previews from PR #1. Both apps include a persistent browser with approval for each step and a results review before sending to Hermes.
- Voice cancellation no longer submits partial recognition on errors. Android limits image decoding and pauses background polling.
- Android release builds use production signing settings when supplied and otherwise remain unsigned.
