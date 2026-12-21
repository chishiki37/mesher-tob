#!/usr/bin/env python3
"""Publish user-reviewable suggestions to Mesher Tob's Tasks tab. Standard library only."""
import argparse
import fcntl
import json
import os
import re
import sys
import tempfile
import time
from pathlib import Path

ID = re.compile(r"^[A-Za-z0-9_-]{1,80}$")
KINDS = ("email", "meeting", "reminder", "document", "goal", "custom")
LIMIT = 50
# Marks a feed written by a publisher that honours the machine's switch (settings.json).
GATE = 1


# Where the last look for suggestions is recorded, beside the feed.
RUN_FILE = "last-run.json"
EVIDENCE_LIMIT = 5


class SuggestionsOff(Exception):
    """Suggestions are off for this machine, so nothing was published."""


class SuggestionExcluded(Exception):
    """The person left this kind of suggestion, or this bot, out on this machine."""


def _settings(home):
    root = Path(home).expanduser()
    return (root / "proactive-tasks" / "settings.json", root / "proactive-tasks-settings.json")


def _switch(path):
    """What one settings file says: True, False, or None when the file isn't there."""
    try:
        text = path.read_text()
    except FileNotFoundError:
        return None
    except OSError:
        return False
    try:
        doc = json.loads(text)
    except ValueError:
        return False
    return isinstance(doc, dict) and doc.get("version") == 1 and doc.get("enabled") is True


def is_enabled(home):
    """The machine's switch. It is kept at <home>/proactive-tasks/settings.json; the apps save a second copy
    at <home>/proactive-tasks-settings.json when that folder can't be made yet. Suggestions are on only when
    at least one of the two exists and every one that exists says on. A copy that says off, is malformed or
    can't be read turns them off, so a stale copy can never undo turning a machine off."""
    answers = [_switch(path) for path in _settings(home)]
    found = [answer for answer in answers if answer is not None]
    return bool(found) and all(found)


def exclusions(home):
    """What the person left out on this machine, as (kinds, bots). The settings files may carry
    "exclude_kinds" and "exclude_sources" beside the switch. Whatever either copy leaves out is left out,
    so a stale copy can never bring a kind or a bot back. A copy that can't be read adds nothing: the
    machine is off then anyway."""
    kinds, sources = set(), set()
    for path in _settings(home):
        try:
            doc = json.loads(path.read_text())
        except (OSError, ValueError):
            continue
        if not isinstance(doc, dict):
            continue
        for key, into in (("exclude_kinds", kinds), ("exclude_sources", sources)):
            values = doc.get(key)
            if isinstance(values, list):
                into.update(v for v in values if isinstance(v, str) and 0 < len(v) <= 100)
    return kinds & set(KINDS), sources


def note_run(root, now, start=False, finish=False, published=0, refused=0):
    """Records a look for suggestions in last-run.json: when it started, when it finished, and how many
    suggestions the publisher took or refused. The counts are the publisher's own, not what a bot reports.
    Call it with the folder's lock held."""
    path = root / RUN_FILE
    doc = None
    if not start:
        try:
            doc = json.loads(path.read_text())
        except (OSError, ValueError):
            doc = None
    fresh = not (isinstance(doc, dict) and doc.get("version") == 1 and isinstance(doc.get("started_at"), int))
    # Publishing after a finished look, without a new --status, is a new look.
    if fresh or (doc.get("finished_at") is not None and not finish):
        doc = {"version": 1, "started_at": now, "finished_at": None, "published": 0, "refused": 0}
    for key, more in (("published", published), ("refused", refused)):
        had = doc.get(key)
        doc[key] = (had if isinstance(had, int) and not isinstance(had, bool) and had >= 0 else 0) + more
    if finish:
        doc["finished_at"] = now
    atomic_json(path, doc)
    return doc


def atomic_json(path, value):
    fd, tmp = tempfile.mkstemp(dir=path.parent, prefix=".tmp-")
    try:
        with os.fdopen(fd, "w") as out:
            json.dump(value, out, ensure_ascii=False, allow_nan=False)
            out.flush()
            os.fsync(out.fileno())
        os.replace(tmp, path)
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)


def publish(home, task, now=None):
    now = int(time.time()) if now is None else now
    if not ID.fullmatch(task["id"]) or task["kind"] not in KINDS:
        raise ValueError("Invalid task ID or kind")
    for key, limit in (("title", 140), ("reason", 500), ("context", 2000), ("source", 100)):
        value = task[key].strip()
        if not value or len(value) > limit:
            raise ValueError(f"{key} must be 1–{limit} characters")
        task[key] = value
    if not 0 <= task["priority"] <= 100 or not 1 <= task["ttl_hours"] <= 720:
        raise ValueError("Priority must be 0–100; TTL must be 1–720 hours")
    # Where the bot saw it, as short plain lines. Optional, so older routines keep working.
    evidence = [line.strip() for line in (task.get("evidence") or [])]
    if len(evidence) > EVIDENCE_LIMIT or any(not line or len(line) > 300 for line in evidence):
        raise ValueError(f"evidence must be at most {EVIDENCE_LIMIT} lines of 1–300 characters")
    root = Path(home).expanduser() / "proactive-tasks"
    root.mkdir(mode=0o700, parents=True, exist_ok=True)
    dismissed = root / "dismissed"
    dismissed.mkdir(mode=0o700, exist_ok=True)
    with (root / ".lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        # Off by default. The person turns a machine on from the app; until then nothing is written.
        if not is_enabled(home):
            raise SuggestionsOff("Suggestions are off for this machine. Nothing was published.")
        kinds, sources = exclusions(home)
        if task["kind"] in kinds or task["source"] in sources:
            note_run(root, now, refused=1)
            what = f"{task['kind']} suggestions" if task["kind"] in kinds else f"suggestions from {task['source']}"
            raise SuggestionExcluded(f"This machine leaves out {what}. Nothing was published.")
        path = root / "feed.json"
        doc = json.loads(path.read_text()) if path.exists() else {"version": 1, "tasks": []}
        if doc.get("version") != 1:
            raise ValueError("Unsupported task feed version")
        # Rows of a kind or from a bot that has since been left out go too.
        rows = [t for t in doc["tasks"] if isinstance(t, dict) and
                isinstance(t.get("id"), str) and ID.fullmatch(t["id"]) and
                isinstance(t.get("expires_at"), int) and t["expires_at"] > now and
                t.get("kind") not in kinds and t.get("source") not in sources and
                not (dismissed / (t["id"] + ".json")).exists()]
        previous = next((t for t in rows if t["id"] == task["id"]), None)
        if not (dismissed / (task["id"] + ".json")).exists():
            item = {k: v for k, v in task.items() if k not in ("ttl_hours", "evidence")}
            if evidence:
                item["evidence"] = evidence
            item["created_at"] = previous["created_at"] if previous else now
            item["expires_at"] = now + task["ttl_hours"] * 3600
            rows = [t for t in rows if t["id"] != task["id"]] + [item]
        rows.sort(key=lambda t: (-t["priority"], -t["created_at"], t["id"]))
        atomic_json(path, {"version": 1, "gate": GATE, "tasks": rows[:LIMIT]})
        note_run(root, now, published=1)
        return rows[:LIMIT]


def main():
    if "--status" in sys.argv[1:] or "--finish" in sys.argv[1:]:
        s = argparse.ArgumentParser(description="--status: print whether suggestions are on for this machine (exit 0 on, 3 off), "
                                    "then what the person left out, and record that a look started. "
                                    "--finish: record that the look is over.")
        s.add_argument("--status", action="store_true")
        s.add_argument("--finish", action="store_true")
        s.add_argument("--home", default="~/.hermes")
        asked = s.parse_args()
        home = asked.home
        root = Path(home).expanduser() / "proactive-tasks"
        root.mkdir(mode=0o700, parents=True, exist_ok=True)
        with (root / ".lock").open("a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            on = is_enabled(home)
            # While the machine is off nothing is written, not even the record of a look.
            run = note_run(root, int(time.time()), start=not asked.finish, finish=asked.finish) if on else None
        if asked.finish:
            print(f"Recorded: {run['published']} published, {run['refused']} left out." if on else "off")
            sys.exit(0 if on else 3)
        print("on" if on else "off")
        if on:
            kinds, sources = exclusions(home)
            if kinds:
                print("Leave out these kinds: " + ", ".join(sorted(kinds)))
            if sources:
                print("Leave out these bots: " + ", ".join(sorted(sources)))
        sys.exit(0 if on else 3)
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--home", default="~/.hermes", help="Home directory of the machine's default Hermes profile")
    p.add_argument("--id", required=True, help="Stable identifier; use a new ID for a new occurrence")
    p.add_argument("--title", required=True)
    p.add_argument("--reason", required=True, help="Why the suggestion matters")
    p.add_argument("--context", required=True, help="Short non-secret context for the chat draft")
    p.add_argument("--source", required=True, help="Hermes profile name of the originating bot")
    p.add_argument("--kind", choices=KINDS, default="custom")
    p.add_argument("--priority", type=int, default=50)
    p.add_argument("--ttl-hours", type=int, default=48)
    p.add_argument("--evidence", action="append", help="Where you saw it and what it says, in one short line. Repeat for up to five.")
    args = vars(p.parse_args())
    home = args.pop("home")
    try:
        publish(home, args)
    except SuggestionsOff as exc:
        print(str(exc) + " Turn this machine on in the app under Suggestions > Machines.", file=sys.stderr)
        sys.exit(3)
    except SuggestionExcluded as exc:
        print(str(exc), file=sys.stderr)
        sys.exit(4)
    except (ValueError, OSError, KeyError) as exc:
        p.error(str(exc))


if __name__ == "__main__":
    main()
