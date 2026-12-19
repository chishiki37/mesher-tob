# Proactive Tasks (iOS and Android)

Tasks is a review inbox for suggestions published by Hermes agents. It is separate from ordinary chats, Pulse, and routines. The apps read the machine's default profile feed on entry, every minute while the screen is active, and when refreshed. They rank the five most important unexpired, undismissed suggestions across signed-in machines, with source bot and machine labels. Search filters these five suggestions. No new server endpoint, hosted service, mail credential, or model is required.

## Enable on a Hermes machine

Copy `scripts/proactive_tasks.py` from this repository to the machine (e.g. `~/.hermes/tools/proactive_tasks.py`). It uses Python 3's standard library on Unix. The default profile's actual home can be supplied with `--home` (default `~/.hermes`). This is the same directory returned by the Webapp's default profile.

Test publishing a suggestion:

```sh
python3 ~/.hermes/tools/proactive_tasks.py \
  --id review-report-2026-12-19 --source default --kind document \
  --title "Review the weekly report" --reason "The draft is ready" \
  --context "Review the report in the workspace; propose edits only." \
  --priority 80 --ttl-hours 48
```

Use the source bot's exact Hermes profile name (not its display name). The source must exist on the **same machine**. Open Tasks and refresh.

For proactive publishing, configure existing Hermes routines or bots to invoke the helper when they identify a concrete action that needs user attention. For example, give a morning routine the instruction:

> Review authorized sources and identify up to five important actionable items. Publish each via proactive_tasks.py with a stable event-specific ID, your own profile name, a brief title and reason, non-secret context, and a priority 0–100. Do not send content externally or execute a suggested action. Omit items that don't need attention. Never include credentials, raw private documents, or sensitive tokens.

This does not enable or schedule routines automatically. Each user controls what the bot observes and how often it runs.

## Protocol v1

`<default-profile-home>/proactive-tasks/feed.json`:

```json
{
  "version": 1,
  "tasks": [{
    "id": "report-2026-12-19",
    "title": "Review the weekly report",
    "reason": "The draft is ready",
    "context": "Review the report; propose edits only.",
    "source": "default",
    "kind": "document",
    "priority": 80,
    "created_at": 1797642000,
    "expires_at": 1797814800
  }]
}
```

The publisher performs locked atomic updates, keeps at most 50 ranked unexpired tasks, and de-duplicates by ID. IDs accept only letters, digits, underscore and hyphen (1–80 characters); reuse an ID to update a suggestion, use a new ID for a new occurrence. Allowed kinds: email, meeting, reminder, document, goal, custom. Dates are Unix seconds. The files are private to the host account; never publish credentials or secrets.

The Dismiss action writes a receipt to `dismissed/<id>.json` on the same profile. Both apps consult receipts; the publisher excludes dismissed IDs permanently. A missing feed is normal. Missing source bots leave Review disabled. Review opens a new side chat and pre-fills its editable composer; it does **not** send a prompt or invoke any tool automatically. Context is explicitly marked untrusted in the draft.

The feature depends on the existing authenticated Hermes Webapp file read/write APIs. No mobile background polling or push notifications are introduced.
