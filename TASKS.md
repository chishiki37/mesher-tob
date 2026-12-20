# Suggestions (iOS and Android)

Suggestions (called Tasks before; the feed and file names keep the old name) is a review inbox for suggestions published by Hermes agents, plus starter Ideas. It is separate from ordinary chats, Pulse, and routines. No new server endpoint, hosted service, mail credential, or model is required.

## Machines are opt-in, one by one

Suggestions are off until you turn a machine on under **Suggestions → Choose machines** (later: **Machines**). Each machine is set up on its own and you can add another at any time.

The switch is saved on the machine, in `<default-profile-home>/proactive-tasks/settings.json`:

```json
{"version": 1, "enabled": true}
```

Anything but exactly that (no file, another version, `false`, unreadable text) means off. Two things follow from it:

- The publisher refuses to publish while the machine is off: it exits with status 3 and writes nothing. `proactive_tasks.py --status` prints `on` or `off` (exit 0 or 3), so a routine can stop early.
- The apps ask each machine before reading its feed and read only machines that say on. A machine that can't be reached counts as not on.

## The managed routine

Turning a machine on also adds one routine to that machine's default bot, named `Suggestions (managed by Mesher Tob)`, on the New routine default schedule (`every day at 8am`). It asks the bot to run `--status`, stop if the machine is off, and otherwise look for up to five items and publish them. The bot's own model does that work.

What stops what:

- A routine is an agent turn that Hermes starts on its schedule, with the prompt as its only input. The `--status` step is therefore run by the bot after its model has started: it is an instruction to the bot and not a guarantee, and it does not sit in front of the model.
- The only thing that stops a run from starting is pausing the routine. The apps pause the managed routine when a machine is turned off and then list the routines again; it is shown as paused only once the machine lists it that way. This relies on the gateway not starting paused routines, which has not been checked against a live gateway.
- The publisher's own check is the hard stop for publishing: whatever a run does, it cannot publish while the machine is off.

The commands in the routine's prompt pass the profile folder and profile name as single shell arguments (single-quoted, with a leading `~/` written as `"$HOME"`), and use `--home=` and `--source=` so a value starting with a dash is not read as an option. A folder or name containing a line break or other control character is refused. The values a bot fills in (title, reason, context) are quoted by the bot, as the prompt tells it to; the apps cannot enforce that.

- The publisher must already be at `<default-profile-home>/tools/proactive_tasks.py`. The apps check that it is there and that it honours the switch, and refuse to turn the machine on otherwise. They never install it.
- Turning a machine off closes publishing first, then pauses the managed routine. A run already in progress finishes and uses the model, but can't publish.
- Adding, resuming or pausing the routine asks for Face ID, fingerprint or passcode, like any routine change. If that is cancelled or fails, the setup screen says the routine is still scheduled (or not scheduled) and offers to finish the step.
- The routine is recognised by its name and by the marker that opens its prompt. A routine with that name but without the marker is treated as yours: the apps leave it alone and won't turn the machine on until it is renamed.

Limits worth knowing:

- An older copy of `proactive_tasks.py` left on a machine does not know the switch and keeps publishing. Replace it with the current one. Feeds written by the current publisher carry `"gate": 1`; the apps flag a machine whose feed lacks it.
- Routines you made yourself are never paused or changed by the apps, and an older one keeps running while a machine is off (it just can't publish). Pause it under the bot's Routines. Start your own suggestion routine with `proactive_tasks.py --status` so it can end early when the machine is off.
- The switch is a file on the machine. It binds the publisher, not a bot that writes `feed.json` by other means.
- Turning a machine off leaves what it already published in its feed until it expires; the apps don't show it while the machine is off.
- The apps save the switch with the Webapp's file write call and then ask the machine again; a change counts only when the machine confirms it. Whether that call creates a missing folder is not known, so if a first turn-on fails, run `proactive_tasks.py --status` once on the machine (it creates the folder and changes nothing else) and try again.

For machines that are on, the apps read the machine's default profile feed on entry, every minute while the screen is active, and when refreshed. They show the five most important unexpired, undismissed suggestions across those machines together, with source bot and machine labels. Search filters these five suggestions.

With two or more machines on, a small **All machines** dropdown lets you show or hide a machine in the list. It is a view filter only: it never turns a machine on or off, it is not saved between launches, and the last machine shown cannot be hidden. The filter is applied before the five are picked.

Suggestions are written on the machine by its bots, with whatever model each bot uses. The phone does not generate them. The apps do not connect Calendar, Gmail or any other app for suggestions, and nothing moves between machines; apps stay per machine under Add capabilities.

## Enable on a Hermes machine

Copy `scripts/proactive_tasks.py` from this repository to the machine (e.g. `~/.hermes/tools/proactive_tasks.py`). It uses Python 3's standard library on Unix. The default profile's actual home can be supplied with `--home` (default `~/.hermes`). This is the same directory returned by the Webapp's default profile.

Turn the machine on in the app first (or write the settings file above), then test publishing a suggestion:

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
