import json
import os
import tempfile
import unittest
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
import subprocess
from proactive_tasks import SuggestionsOff, is_enabled, publish

SCRIPT = str(Path(__file__).resolve().parents[1] / "scripts" / "proactive_tasks.py")
# Exactly what the apps write to <home>/proactive-tasks/settings.json.
ON = '{"version":1,"enabled":true}'
OFF = '{"version":1,"enabled":false}'


def switch(home, text):
    root = Path(home) / "proactive-tasks"
    root.mkdir(parents=True, exist_ok=True)
    (root / "settings.json").write_text(text)


def legacy_publish(home, t, now):
    """The publisher as shipped before the switch existed: it never looks at settings.json."""
    root = Path(home) / "proactive-tasks"
    (root / "dismissed").mkdir(parents=True, exist_ok=True)
    path = root / "feed.json"
    doc = json.loads(path.read_text()) if path.exists() else {"version": 1, "tasks": []}
    item = {k: v for k, v in t.items() if k != "ttl_hours"}
    item.update(created_at=now, expires_at=now + t["ttl_hours"] * 3600)
    path.write_text(json.dumps({"version": 1, "tasks": doc["tasks"] + [item]}))


def cli(home, *extra, id="cli"):
    return subprocess.run([sys.executable, SCRIPT, "--home", str(home), *extra] if "--status" in extra else
                          [sys.executable, SCRIPT, "--home", str(home), "--id", id, "--title", "Review", "--reason", "Due",
                           "--context", "Draft", "--source", "default", *extra], capture_output=True, text=True)


def task(id="a", priority=50, **kwargs):
    return dict(id=id, title="Review the report", reason="Due soon", context="Draft only",
                source="default", kind="document", priority=priority, ttl_hours=2, **kwargs)


class TasksTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name) / "proactive-tasks"
        switch(self.temp.name, ON)

    def publish(self, t, now=100):
        rows = publish(self.temp.name, t, now)
        self.assertEqual(json.loads((self.root / "feed.json").read_text())["tasks"], rows)
        return rows

    def test_rank_and_idempotency(self):
        self.publish(task("a", 50))
        self.publish(task("b", 90))
        rows = self.publish(task("a", 80), 200)
        self.assertEqual([t["id"] for t in rows], ["b", "a"])
        self.assertEqual(rows[1]["created_at"], 100)

    def test_dismissed_does_not_return(self):
        self.publish(task("a"))
        (self.root / "dismissed" / "a.json").write_text('{"dismissed":true}')
        self.assertEqual(self.publish(task("a"), 300), [])
        self.assertEqual(len(self.publish(task("a_next"), 300)), 1)

    def test_expiry(self):
        self.publish(task("a"))
        self.assertEqual([t["id"] for t in self.publish(task("b"), 10000)], ["b"])

    def test_invalid_inputs(self):
        for invalid in [task("../escape"), task("a", 101), task("a", -1)]:
            with self.assertRaises(ValueError):
                publish(self.temp.name, invalid, 100)

    def test_bounded(self):
        for i in range(55):
            rows = self.publish(task(str(i), i))
        self.assertEqual(len(rows), 50)
        self.assertEqual(rows[0]["priority"], 54)


class MachineSwitchTest(unittest.TestCase):
    """Suggestions are opt-in per machine, and the choice lives on the machine."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.a = Path(self.temp.name) / "machine-a"
        self.b = Path(self.temp.name) / "machine-b"

    def feed(self, home):
        path = Path(home) / "proactive-tasks" / "feed.json"
        return json.loads(path.read_text()) if path.exists() else None

    def test_off_by_default(self):
        self.assertFalse(is_enabled(self.a))
        with self.assertRaises(SuggestionsOff):
            publish(self.a, task("a"), 100)
        self.assertIsNone(self.feed(self.a))

    def test_opt_in_then_opt_out(self):
        switch(self.a, ON)
        self.assertEqual([t["id"] for t in publish(self.a, task("a"), 100)], ["a"])
        self.assertEqual(self.feed(self.a)["gate"], 1)
        switch(self.a, OFF)
        before = (self.a / "proactive-tasks" / "feed.json").read_text()
        with self.assertRaises(SuggestionsOff):
            publish(self.a, task("b"), 200)
        with self.assertRaises(SuggestionsOff):
            publish(self.a, task("a", 99), 200)
        self.assertEqual((self.a / "proactive-tasks" / "feed.json").read_text(), before)
        switch(self.a, ON)
        self.assertEqual([t["id"] for t in publish(self.a, task("b", 90), 300)], ["b", "a"])

    def test_anything_but_an_explicit_on_is_off(self):
        for text in ("", "not json", "[]", "null", '{"enabled":true}', '{"version":2,"enabled":true}',
                     '{"version":1,"enabled":1}', '{"version":1,"enabled":"true"}', '{"version":1}', OFF):
            switch(self.a, text)
            self.assertFalse(is_enabled(self.a), text)
            with self.assertRaises(SuggestionsOff):
                publish(self.a, task("a"), 100)
        self.assertIsNone(self.feed(self.a))

    def test_machines_are_isolated(self):
        switch(self.a, ON)
        publish(self.a, task("a"), 100)
        with self.assertRaises(SuggestionsOff):
            publish(self.b, task("a"), 100)
        self.assertIsNone(self.feed(self.b))
        switch(self.b, ON)
        switch(self.a, OFF)
        publish(self.b, task("b"), 100)
        with self.assertRaises(SuggestionsOff):
            publish(self.a, task("c"), 100)
        self.assertEqual([t["id"] for t in self.feed(self.a)["tasks"]], ["a"])
        self.assertEqual([t["id"] for t in self.feed(self.b)["tasks"]], ["b"])

    def test_choice_survives_a_restart(self):
        # Every run is a new process that knows nothing but what is on disk.
        off = cli(self.a)
        self.assertEqual(off.returncode, 3)
        self.assertIn("Suggestions are off for this machine", off.stderr)
        self.assertEqual(cli(self.a, "--status").stdout.strip(), "off")
        self.assertIsNone(self.feed(self.a))
        switch(self.a, ON)
        self.assertEqual(cli(self.a).returncode, 0)
        self.assertEqual(cli(self.a, "--status").returncode, 0)
        self.assertEqual(cli(self.a, id="again").returncode, 0)
        self.assertEqual(len(self.feed(self.a)["tasks"]), 2)
        switch(self.a, OFF)
        self.assertEqual(cli(self.a, id="later").returncode, 3)
        self.assertEqual(cli(self.a, "--status").returncode, 3)
        self.assertEqual(len(self.feed(self.a)["tasks"]), 2)

    def test_status_makes_the_folder_the_app_writes_to(self):
        self.assertEqual(cli(self.a, "--status").returncode, 3)
        self.assertTrue((self.a / "proactive-tasks").is_dir())
        self.assertFalse((self.a / "proactive-tasks" / "settings.json").exists())

    def test_first_run_without_the_folder_fails_then_retries(self):
        # A write call that does not create folders (the machine's file API may behave this way).
        def app_write(home, text):
            (Path(home) / "proactive-tasks" / "settings.json").write_text(text)
        with self.assertRaises(FileNotFoundError):
            app_write(self.a, ON)
        # The failed attempt changed nothing: still off, nothing published.
        self.assertFalse(is_enabled(self.a))
        self.assertEqual(cli(self.a).returncode, 3)
        self.assertIsNone(self.feed(self.a))
        # The remedy the apps name creates the folder without turning anything on.
        self.assertEqual(cli(self.a, "--status").returncode, 3)
        app_write(self.a, ON)
        self.assertTrue(is_enabled(self.a))
        self.assertEqual(cli(self.a, id="after-retry").returncode, 0)
        self.assertEqual([t["id"] for t in self.feed(self.a)["tasks"]], ["after-retry"])

    def test_legacy_publisher_ignores_the_switch_and_is_recognisable(self):
        # An older copy of the script left on a machine still writes while the machine is off.
        # The switch cannot stop it; its feed carries no gate mark, which is how the apps flag it.
        switch(self.a, OFF)
        legacy_publish(self.a, task("old"), 100)
        self.assertEqual([t["id"] for t in self.feed(self.a)["tasks"]], ["old"])
        self.assertNotIn("gate", self.feed(self.a))
        # The current publisher still refuses, and leaves the legacy feed as it found it.
        with self.assertRaises(SuggestionsOff):
            publish(self.a, task("new"), 100)
        self.assertNotIn("gate", self.feed(self.a))
        # Once the machine is on, the current publisher takes the feed over and marks it.
        switch(self.a, ON)
        rows = publish(self.a, task("new", 90), 150)
        self.assertEqual([t["id"] for t in rows], ["new", "old"])
        self.assertEqual(self.feed(self.a)["gate"], 1)


def shell_quote(text):
    """The rule both apps implement (SuggestionRoutine.shellQuote)."""
    return "'" + text.replace("'", "'\\''") + "'"


def shell_path(path):
    if path == "~":
        return '"$HOME"'
    if path.startswith("~/"):
        return '"$HOME"' + shell_quote(path[1:])
    return shell_quote(path)


def routine_commands(home, profile):
    tool = "python3 " + shell_path(home + "/tools/proactive_tasks.py") + " --home=" + shell_path(home)
    return (tool + " --status",
            tool + " --id <stable-event-id> --source=" + shell_quote(profile) + " --kind <email|meeting|reminder|document|goal|custom>"
            " --title <short title> --reason <why it matters> --context <short, non-secret context> --priority <0-100> --ttl-hours 48")


VECTORS = Path(__file__).resolve().parent / "suggestion_command_vectors.json"
# What a bot is told to do with each <...>: one single-quoted shell argument. These try to break out.
NASTY = {"<stable-event-id>": "evt-1", "<email|meeting|reminder|document|goal|custom>": "custom",
         "<short title>": "Review; touch PWNED $(touch PWNED) `touch PWNED` it's \"q\"",
         "<why it matters>": "-due && touch PWNED", "<short, non-secret context>": "a | touch PWNED > PWNED", "<0-100>": "50"}


class ManagedRoutineCommandsTest(unittest.TestCase):
    """The exact commands the managed routine carries (the vectors the Swift and Kotlin tests pin their
    generators to), run for real under sh with hostile folder and profile names."""

    def setUp(self):
        import shutil
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.tmp = Path(self.temp.name).resolve()
        self.assertNotIn("'", str(self.tmp))
        self.user_home = self.tmp / "user home"
        self.cwd = self.tmp / "cwd"
        self.cwd.mkdir()
        self.user_home.mkdir()
        self.vectors = json.loads(VECTORS.read_text())
        self.copy = lambda home: (os.makedirs(home / "tools", exist_ok=True), shutil.copy(SCRIPT, home / "tools" / "proactive_tasks.py"))

    def real(self, text):
        return text.replace("{TMP}", str(self.tmp))

    def folder(self, home):
        """Where the shell and the publisher should end up for this home."""
        home = self.real(home)
        return self.user_home / home[2:] if home.startswith("~/") else Path(home)

    def sh(self, command):
        env = dict(os.environ, HOME=str(self.user_home))
        return subprocess.run(["/bin/sh", "-c", command], cwd=self.cwd, env=env, capture_output=True, text=True)

    def assert_nothing_else_ran(self):
        strays = [p for p in self.tmp.rglob("*") if p.name == "PWNED" or p.name.startswith("PWNED")]
        self.assertEqual(strays, [])
        self.assertEqual(list(self.cwd.iterdir()), [])

    def test_vectors_follow_the_quoting_rule(self):
        self.assertGreaterEqual(len(self.vectors), 7)
        for v in self.vectors:
            self.assertEqual((v["status"], v["publish"]), routine_commands(v["home"], v["profile"]), v["home"])
        text = " ".join(v["home"] + v["profile"] for v in self.vectors)
        for hostile in (" ", "'", '"', ";", "$(", "`", "&", "|", "*", "?", "<", ">", "\\", "~/"):
            self.assertIn(hostile, text)
        self.assertTrue(any(v["profile"].startswith("-") for v in self.vectors))

    def test_status_command_reaches_the_right_folder_and_runs_nothing_else(self):
        for v in self.vectors:
            home = self.folder(v["home"])
            self.copy(home)
            off = self.sh(self.real(v["status"]))
            self.assertEqual((off.stdout.strip(), off.returncode), ("off", 3), off.stderr)
            switch(home, ON)
            on = self.sh(self.real(v["status"]))
            self.assertEqual((on.stdout.strip(), on.returncode), ("on", 0), on.stderr)
            self.assert_nothing_else_ran()

    def test_publish_command_keeps_every_value_as_one_argument(self):
        for v in self.vectors:
            home = self.folder(v["home"])
            self.copy(home)
            command = self.real(v["publish"])
            for slot, value in NASTY.items():
                self.assertEqual(command.count(slot), 1, slot)
                command = command.replace(slot, shell_quote(value))
            # Off: refused, nothing written.
            refused = self.sh(command)
            self.assertEqual(refused.returncode, 3, refused.stderr)
            self.assertFalse((home / "proactive-tasks" / "feed.json").exists())
            switch(home, ON)
            done = self.sh(command)
            self.assertEqual(done.returncode, 0, done.stderr)
            item = json.loads((home / "proactive-tasks" / "feed.json").read_text())["tasks"][0]
            self.assertEqual(item["source"], v["profile"])
            self.assertEqual((item["title"], item["reason"], item["context"]),
                             (NASTY["<short title>"], NASTY["<why it matters>"], NASTY["<short, non-secret context>"]))
            self.assertEqual((item["kind"], item["priority"], item["expires_at"] - item["created_at"]), ("custom", 50, 48 * 3600))
            self.assert_nothing_else_ran()

    def test_on_off_restart_and_two_machines(self):
        a, b = self.vectors[1], self.vectors[3]
        home_a, home_b = self.folder(a["home"]), self.folder(b["home"])
        self.copy(home_a)
        self.copy(home_b)
        def publish(v, id):
            command = self.real(v["publish"])
            for slot, value in dict(NASTY, **{"<stable-event-id>": id}).items():
                command = command.replace(slot, shell_quote(value))
            return self.sh(command).returncode
        def ids(home):
            path = home / "proactive-tasks" / "feed.json"
            return sorted(t["id"] for t in json.loads(path.read_text())["tasks"]) if path.exists() else None
        switch(home_a, ON)
        self.assertEqual(self.sh(self.real(a["status"])).stdout.strip(), "on")
        self.assertEqual(publish(a, "evt-1"), 0)
        # The other machine was never turned on.
        self.assertEqual(self.sh(self.real(b["status"])).stdout.strip(), "off")
        self.assertEqual(publish(b, "evt-1"), 3)
        self.assertIsNone(ids(home_b))
        # A later run is a new process: the choice is still there.
        self.assertEqual(publish(a, "evt-2"), 0)
        # Opt-out. A run that had already passed step 1 reaches step 3 and is refused.
        switch(home_a, OFF)
        self.assertEqual(publish(a, "evt-3"), 3)
        self.assertEqual(self.sh(self.real(a["status"])).returncode, 3)
        self.assertEqual(ids(home_a), ["evt-1", "evt-2"])
        # Turning b on later does not turn a back on.
        switch(home_b, ON)
        self.assertEqual(publish(b, "evt-9"), 0)
        self.assertEqual(self.sh(self.real(a["status"])).returncode, 3)
        self.assert_nothing_else_ran()


if __name__ == "__main__":
    unittest.main()
