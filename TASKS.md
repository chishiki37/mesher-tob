# Suggestions (iOS and Android)

Suggestions (called Tasks before; the feed and file names keep the old name) is a review inbox for suggestions published by Hermes agents, plus starter Ideas. It is separate from ordinary chats, Pulse, and routines. No new server endpoint, hosted service, mail credential, or model is required.

## Machines are opt-in, one by one

Suggestions are off until you turn a machine on under **Suggestions → Choose machines** (later: **Machines**). Each machine is set up on its own and you can add another at any time.

The switch is saved on the machine, in `<default-profile-home>/proactive-tasks/settings.json`:

```json
{"version": 1, "enabled": true}
```

The file call the apps use is not known to create folders, and that folder does not exist until a machine has published once. So the apps try the usual place first and, when it doesn't take the switch (or a second copy already exists), also save the same text to `<default-profile-home>/proactive-tasks-settings.json`. The publisher and both apps read the two places the same way:

- Suggestions are on only when at least one of the two files exists and every one that exists says exactly on.
- A copy that says off, is malformed, or can't be read means off. A stale copy can never undo turning a machine off, and a single successful write of off in either place is enough.
- No file at all means off.

Two things follow:

- The publisher refuses to publish while the machine is off: it exits with status 3 and writes nothing. `proactive_tasks.py --status` prints `on` or `off` (exit 0 or 3), so a routine can stop early.
- The apps ask each machine before reading its feed and read only machines that say on. A machine that can't be reached counts as not on.

## The managed routine

Turning a machine on also adds one routine to that machine's default bot, named `Suggestions (managed by Mesher Tob)`, every day at 8am (sent as the cron line `0 8 * * *`: Hermes's schedule parser takes cron lines and intervals such as `every 4h`, and refuses `every day at 8am`). It asks the bot to run `--status`, stop if the machine is off, look for up to five items, publish each with where it saw it, and finish with `--finish`. The bot's own model does that work.

## Options for a machine

Each machine that is on has **Options** on the machines screen:

- **Last check.** The publisher keeps `proactive-tasks/last-run.json`: when a check started (`--status`), when it finished (`--finish`), and how many suggestions it took or refused. The counts are the publisher's own, not what a bot reports. The list shows it too ("Last checked 2 h ago: nothing new"), so a check that found nothing can be told from one that never ran. A check that started and never recorded a finish says so. Nothing is recorded while a machine is off.
- **How often.** Every day at 8am, weekdays at 8am, twice a day, every 4 hours or every hour. The gateway has no call that edits a routine, so the apps remove the managed routine and add it again with the new schedule, behind one fingerprint, face or passcode confirmation. If the add fails the routine is gone; the screen says it isn't scheduled and offers to schedule it. A schedule you set yourself in Hermes is shown as it is listed.
- **Check now.** Adds a one-off routine named `Suggestions now (managed by Mesher Tob)` (schedule `1m`) with the same instructions. Hermes runs it within a minute or two and removes it afterwards. It uses the default bot's model like any run, needs the same confirmation, and can't publish while the machine is off. Only one can wait at a time; turning the machine off pauses one that hasn't started.
- **Kinds and bots to include.** Turning one off saves it beside the switch, in the same two settings files: `{"version":1,"enabled":true,"exclude_kinds":["email"],"exclude_sources":["night owl"]}`. The publisher refuses those kinds and those bots (exit status 4), drops rows it already published for them the next time it publishes, and `--status` prints them so the bot is told to skip them. That last part is an instruction to the bot and not a guarantee about what it reads. Whatever either copy of the settings leaves out is left out. The apps also hide matching suggestions straight away.

A machine set up before this has the earlier publisher and an earlier routine (no evidence, no record of a check). The machines screen says so and offers **Update this machine**, which replaces the publisher where it is and makes the routine again, as often as it ran before. Until then Options that need the new publisher say to update first.

What stops what:

- A routine is an agent turn that Hermes starts on its schedule, with the prompt as its only input. The `--status` step is therefore run by the bot after its model has started: it is an instruction to the bot and not a guarantee, and it does not sit in front of the model.
- The only thing that stops a run from starting is pausing the routine. The apps pause the managed routine when a machine is turned off and then list the routines again; it is shown as paused only once the machine lists it that way. This relies on the gateway not starting paused routines, which has not been checked against a live gateway.
- The publisher's own check is the hard stop for publishing: whatever a run does, it cannot publish while the machine is off.

The commands in the routine's prompt pass the profile folder and profile name as single shell arguments (single-quoted, with a leading `~/` written as `"$HOME"`), and use `--home=` and `--source=` so a value starting with a dash is not read as an option. A folder or name containing a line break or other control character is refused. The values a bot fills in (title, reason, context) are quoted by the bot, as the prompt tells it to; the apps cannot enforce that.

- The apps put the publisher on the machine themselves. They look in `<default-profile-home>/tools/proactive_tasks.py` and then `<default-profile-home>/proactive_tasks.py`:
  - a copy that honours the switch is used as it is (the app's own, or a newer or adapted one);
  - if neither place has a file, the app saves the copy it carries (the tools folder first, the profile folder if that write fails), reads it back, and continues only if it got the same file back;
  - an unmodified earlier publisher from this project is replaced where it is;
  - any other file is left alone. The app's copy goes in the other place if that is free; if both places hold files it doesn't recognise, the machine is not turned on and the screen says which files are in the way;
  - if a place can't be read, nothing is written.
- Turning a machine off closes publishing first, then pauses the managed routine. A run already in progress finishes and uses the model, but can't publish.
- Adding, replacing, resuming or pausing the routine asks for Face ID, fingerprint or passcode, like any routine change. If that is cancelled or fails, the setup screen says the routine is still scheduled (or not scheduled) and offers to finish the step.
- The routine is recognised by its name and by the marker that opens its prompt. A routine with that name but without the marker is treated as yours: the apps leave it alone and won't turn the machine on until it is renamed.

Limits worth knowing:

- An older copy of `proactive_tasks.py` somewhere else on a machine (not in the two places above) does not know the switch and keeps publishing if a routine of yours still runs it. Feeds written by the current publisher carry `"gate": 1`; the apps flag a machine whose feed lacks it.
- Routines you made yourself are never paused or changed by the apps, and an older one keeps running while a machine is off (it just can't publish). Pause it under the bot's Routines. Start your own suggestion routine with `proactive_tasks.py --status` so it can end early when the machine is off.
- The switch is a file on the machine. It binds the publisher, not a bot that writes `feed.json` by other means.
- Turning a machine off leaves what it already published in its feed until it expires; the apps don't show it while the machine is off.
- The apps save the switch and the publisher with the Webapp's file write call and then read them back; a change counts only when the machine gives the same thing back. If the usual settings file is later removed by hand while an old second copy still says on, that copy counts again; the apps warn when they could not update a second copy during opt-out.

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

A suggestion may carry `"evidence"`: up to five short lines (300 characters each) saying where the bot saw it, given with `--evidence` once per line. The apps show them on the card under "Where it was seen" and put them in the chat draft. Feeds without it read as before.

The publisher performs locked atomic updates, keeps at most 50 ranked unexpired tasks, and de-duplicates by ID. IDs accept only letters, digits, underscore and hyphen (1–80 characters); reuse an ID to update a suggestion, use a new ID for a new occurrence. Allowed kinds: email, meeting, reminder, document, goal, custom. Dates are Unix seconds. The files are private to the host account; never publish credentials or secrets.

The Dismiss action writes a receipt to `dismissed/<id>.json` on the same profile. Both apps consult receipts; the publisher excludes dismissed IDs permanently. A missing feed is normal. Missing source bots leave Review disabled. Review opens a new side chat and pre-fills its editable composer; it does **not** send a prompt or invoke any tool automatically. Context is explicitly marked untrusted in the draft.

The feature depends on the existing authenticated Hermes Webapp file read/write APIs. No mobile background polling or push notifications are introduced.
