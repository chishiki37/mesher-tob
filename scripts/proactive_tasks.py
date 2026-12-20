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


class SuggestionsOff(Exception):
    """Suggestions are off for this machine, so nothing was published."""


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
    root = Path(home).expanduser()
    answers = [_switch(path) for path in (root / "proactive-tasks" / "settings.json", root / "proactive-tasks-settings.json")]
    found = [answer for answer in answers if answer is not None]
    return bool(found) and all(found)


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
    root = Path(home).expanduser() / "proactive-tasks"
    root.mkdir(mode=0o700, parents=True, exist_ok=True)
    dismissed = root / "dismissed"
    dismissed.mkdir(mode=0o700, exist_ok=True)
    with (root / ".lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        # Off by default. The person turns a machine on from the app; until then nothing is written.
        if not is_enabled(home):
            raise SuggestionsOff("Suggestions are off for this machine. Nothing was published.")
        path = root / "feed.json"
        doc = json.loads(path.read_text()) if path.exists() else {"version": 1, "tasks": []}
        if doc.get("version") != 1:
            raise ValueError("Unsupported task feed version")
        rows = [t for t in doc["tasks"] if isinstance(t, dict) and
                isinstance(t.get("id"), str) and ID.fullmatch(t["id"]) and
                isinstance(t.get("expires_at"), int) and t["expires_at"] > now and
                not (dismissed / (t["id"] + ".json")).exists()]
        previous = next((t for t in rows if t["id"] == task["id"]), None)
        if not (dismissed / (task["id"] + ".json")).exists():
            item = {k: v for k, v in task.items() if k != "ttl_hours"}
            item["created_at"] = previous["created_at"] if previous else now
            item["expires_at"] = now + task["ttl_hours"] * 3600
            rows = [t for t in rows if t["id"] != task["id"]] + [item]
        rows.sort(key=lambda t: (-t["priority"], -t["created_at"], t["id"]))
        atomic_json(path, {"version": 1, "gate": GATE, "tasks": rows[:LIMIT]})
        return rows[:LIMIT]


def main():
    if "--status" in sys.argv[1:]:
        s = argparse.ArgumentParser(description="Print whether suggestions are on for this machine (exit 0 on, 3 off).")
        s.add_argument("--status", action="store_true")
        s.add_argument("--home", default="~/.hermes")
        home = s.parse_args().home
        (Path(home).expanduser() / "proactive-tasks").mkdir(mode=0o700, parents=True, exist_ok=True)
        on = is_enabled(home)
        print("on" if on else "off")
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
    args = vars(p.parse_args())
    home = args.pop("home")
    try:
        publish(home, args)
    except SuggestionsOff as exc:
        print(str(exc) + " Turn this machine on in the app under Suggestions > Machines.", file=sys.stderr)
        sys.exit(3)
    except (ValueError, OSError, KeyError) as exc:
        p.error(str(exc))


if __name__ == "__main__":
    main()
