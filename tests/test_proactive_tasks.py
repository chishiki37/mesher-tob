import json
import os
import tempfile
import unittest
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
import subprocess
from proactive_tasks import SuggestionExcluded, SuggestionsOff, exclusions, is_enabled, publish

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
    return subprocess.run([sys.executable, SCRIPT, "--home", str(home), *extra] if "--status" in extra or "--finish" in extra else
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

    def test_a_fresh_machine_can_be_on_from_the_second_place_alone(self):
        other = self.a / "proactive-tasks-settings.json"
        self.a.mkdir()
        other.write_text(ON)
        self.assertTrue(is_enabled(self.a))
        self.assertEqual([t["id"] for t in publish(self.a, task("a"), 100)], ["a"])
        # Publishing made the folder but no settings file there: the choice is unchanged.
        self.assertTrue((self.a / "proactive-tasks").is_dir())
        self.assertTrue(is_enabled(self.a))
        other.write_text(OFF)
        with self.assertRaises(SuggestionsOff):
            publish(self.a, task("b"), 200)

    def test_an_off_in_either_place_beats_an_on_in_the_other(self):
        other = self.a / "proactive-tasks-settings.json"
        self.a.mkdir()
        other.write_text(ON)
        for first in (OFF, "", "not json", '{"version":2,"enabled":true}'):
            switch(self.a, first)
            self.assertFalse(is_enabled(self.a), first)
            with self.assertRaises(SuggestionsOff):
                publish(self.a, task("c"), 300)
        # And the other way round: a stale copy that says off is not overridden by the usual file.
        switch(self.a, ON)
        other.write_text(OFF)
        self.assertFalse(is_enabled(self.a))
        other.write_text(ON)
        self.assertTrue(is_enabled(self.a))

    def test_neither_settings_file_ever_means_on_by_accident(self):
        self.a.mkdir()
        other = self.a / "proactive-tasks-settings.json"
        for text in ("", "not json", "[]", "null", '{"enabled":true}', '{"version":1,"enabled":1}', OFF):
            other.write_text(text)
            self.assertFalse(is_enabled(self.a), text)
        os.remove(other)
        self.assertFalse(is_enabled(self.a))
        # A settings path that can't be read as a file is not an on either, even beside a copy that says on.
        (self.a / "proactive-tasks" / "settings.json").mkdir(parents=True)
        other.write_text(ON)
        self.assertFalse(is_enabled(self.a))
        self.assertEqual(cli(self.a, "--status").stdout.strip(), "off")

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


class RunRecordEvidenceAndExclusionsTest(unittest.TestCase):
    """What a run leaves behind (last-run.json), where a suggestion was seen (evidence), and what a machine
    leaves out (exclude_kinds / exclude_sources beside the switch)."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.home = Path(self.temp.name) / "home"
        self.root = self.home / "proactive-tasks"

    def run_record(self):
        return json.loads((self.root / "last-run.json").read_text())

    def feed(self):
        return json.loads((self.root / "feed.json").read_text())["tasks"]

    def test_a_run_is_recorded_from_status_to_finish(self):
        switch(self.home, ON)
        self.assertEqual(cli(self.home, "--status").stdout, "on\n")
        started = self.run_record()
        self.assertEqual((started["version"], started["finished_at"], started["published"], started["refused"]), (1, None, 0, 0))
        self.assertEqual(cli(self.home, id="one").returncode, 0)
        self.assertEqual(cli(self.home, id="two").returncode, 0)
        done = cli(self.home, "--finish")
        self.assertEqual((done.returncode, done.stdout.strip()), (0, "Recorded: 2 published, 0 left out."))
        run = self.run_record()
        self.assertEqual((run["published"], run["started_at"]), (2, started["started_at"]))
        self.assertGreaterEqual(run["finished_at"], run["started_at"])
        # A run that finds nothing still leaves a record, so "nothing new" can be told from "never ran".
        self.assertEqual(cli(self.home, "--status").returncode, 0)
        self.assertEqual(cli(self.home, "--finish").stdout.strip(), "Recorded: 0 published, 0 left out.")
        self.assertEqual(self.run_record()["published"], 0)

    def test_nothing_is_recorded_while_the_machine_is_off(self):
        for flag in ("--status", "--finish"):
            got = cli(self.home, flag)
            self.assertEqual((got.returncode, got.stdout.strip()), (3, "off"))
        self.assertFalse((self.root / "last-run.json").exists())
        switch(self.home, OFF)
        self.assertEqual(cli(self.home, "--finish").returncode, 3)
        self.assertFalse((self.root / "last-run.json").exists())

    def test_publishing_without_status_still_leaves_a_record(self):
        switch(self.home, ON)
        publish(self.home, task("a"), 100)
        self.assertEqual((self.run_record()["started_at"], self.run_record()["published"]), (100, 1))
        cli(self.home, "--finish")
        # After a finished run, a later publish starts a new record instead of adding to the old one.
        publish(self.home, task("b"), 10 ** 10)
        self.assertEqual((self.run_record()["started_at"], self.run_record()["published"], self.run_record()["finished_at"]), (10 ** 10, 1, None))

    def test_a_damaged_record_is_replaced(self):
        switch(self.home, ON)
        (self.root / "last-run.json").write_text("{oops")
        publish(self.home, task("a"), 100)
        self.assertEqual(self.run_record()["published"], 1)
        (self.root / "last-run.json").write_text('{"version":1,"started_at":1,"finished_at":null,"published":"many","refused":true}')
        publish(self.home, task("b"), 100)
        self.assertEqual((self.run_record()["published"], self.run_record()["refused"]), (1, 0))

    def test_evidence_is_kept_with_the_suggestion(self):
        switch(self.home, ON)
        publish(self.home, task("a", evidence=["  Inbox: Dana asked for the report by Friday  ", "Follow-up: no draft yet"]), 100)
        self.assertEqual(self.feed()[0]["evidence"], ["Inbox: Dana asked for the report by Friday", "Follow-up: no draft yet"])
        # None given: the row is exactly what it was before evidence existed.
        publish(self.home, task("b"), 100)
        self.assertNotIn("evidence", next(t for t in self.feed() if t["id"] == "b"))
        got = cli(self.home, "--evidence", "Chat: asked three Mondays in a row", "--evidence", "Routine: digest missed", id="c")
        self.assertEqual(got.returncode, 0, got.stderr)
        self.assertEqual(next(t for t in self.feed() if t["id"] == "c")["evidence"], ["Chat: asked three Mondays in a row", "Routine: digest missed"])

    def test_evidence_is_bounded(self):
        switch(self.home, ON)
        for bad in (["x"] * 6, [""], ["   "], ["y" * 301]):
            with self.assertRaises(ValueError):
                publish(self.home, task("a", evidence=bad), 100)
        self.assertFalse((self.root / "feed.json").exists())
        publish(self.home, task("a", evidence=["y" * 300] * 5), 100)
        self.assertEqual(len(self.feed()[0]["evidence"]), 5)

    def test_left_out_kinds_and_bots_are_refused_and_counted(self):
        switch(self.home, '{"version":1,"enabled":true,"exclude_kinds":["email"],"exclude_sources":["night owl"]}')
        self.assertEqual(exclusions(self.home), ({"email"}, {"night owl"}))
        status = cli(self.home, "--status")
        self.assertEqual(status.stdout.splitlines(), ["on", "Leave out these kinds: email", "Leave out these bots: night owl"])
        with self.assertRaises(SuggestionExcluded):
            publish(self.home, dict(task("mail"), kind="email"), 100)
        with self.assertRaises(SuggestionExcluded):
            publish(self.home, dict(task("owl"), source="night owl"), 100)
        self.assertFalse((self.root / "feed.json").exists())
        publish(self.home, task("doc"), 100)
        self.assertEqual([t["id"] for t in self.feed()], ["doc"])
        self.assertEqual((self.run_record()["published"], self.run_record()["refused"]), (1, 2))
        refused = cli(self.home, "--kind", "email", id="mail2")
        self.assertEqual(refused.returncode, 4)
        self.assertIn("leaves out email suggestions", refused.stderr)

    def test_leaving_something_out_later_drops_what_was_published(self):
        switch(self.home, ON)
        publish(self.home, dict(task("mail"), kind="email"), 100)
        publish(self.home, task("doc"), 100)
        switch(self.home, '{"version":1,"enabled":true,"exclude_kinds":["email"],"exclude_sources":[]}')
        publish(self.home, task("doc2"), 100)
        self.assertEqual(sorted(t["id"] for t in self.feed()), ["doc", "doc2"])

    def test_either_copy_leaving_something_out_keeps_it_out(self):
        switch(self.home, ON)
        (self.home / "proactive-tasks-settings.json").write_text('{"version":1,"enabled":true,"exclude_kinds":["meeting"],"exclude_sources":[]}')
        self.assertEqual(exclusions(self.home), ({"meeting"}, set()))
        with self.assertRaises(SuggestionExcluded):
            publish(self.home, dict(task("m"), kind="meeting"), 100)

    def test_malformed_exclusions_leave_nothing_out_and_never_turn_a_machine_on(self):
        for text in ('{"version":1,"enabled":true,"exclude_kinds":"email","exclude_sources":7}',
                     '{"version":1,"enabled":true,"exclude_kinds":["nope",3,null],"exclude_sources":[""]}'):
            switch(self.home, text)
            self.assertEqual(exclusions(self.home), (set(), set()))
            self.assertTrue(is_enabled(self.home))
        switch(self.home, '{"version":1,"enabled":false,"exclude_kinds":[],"exclude_sources":[]}')
        self.assertFalse(is_enabled(self.home))
        with self.assertRaises(SuggestionsOff):
            publish(self.home, task("a"), 100)


def shell_quote(text):
    """The rule both apps implement (SuggestionRoutine.shellQuote)."""
    return "'" + text.replace("'", "'\\''") + "'"


def shell_path(path):
    if path == "~":
        return '"$HOME"'
    if path.startswith("~/"):
        return '"$HOME"' + shell_quote(path[1:])
    return shell_quote(path)


def routine_commands(publisher, home, profile):
    tool = "python3 " + shell_path(publisher) + " --home=" + shell_path(home)
    return (tool + " --status",
            tool + " --id <stable-event-id> --source=" + shell_quote(profile) + " --kind <email|meeting|reminder|document|goal|custom>"
            " --title <short title> --reason <why it matters> --context <short, non-secret context> --priority <0-100> --ttl-hours 48"
            " --evidence <where you saw it: what it says>")


def finish_command(publisher, home):
    return "python3 " + shell_path(publisher) + " --home=" + shell_path(home) + " --finish"


VECTORS = Path(__file__).resolve().parent / "suggestion_command_vectors.json"
# What a bot is told to do with each <...>: one single-quoted shell argument. These try to break out.
NASTY = {"<stable-event-id>": "evt-1", "<email|meeting|reminder|document|goal|custom>": "custom",
         "<short title>": "Review; touch PWNED $(touch PWNED) `touch PWNED` it's \"q\"",
         "<why it matters>": "-due && touch PWNED", "<short, non-secret context>": "a | touch PWNED > PWNED", "<0-100>": "50",
         "<where you saw it: what it says>": "--inbox: it's \"due\" $(touch PWNED) > PWNED"}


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
        def copy(v):
            # Put the publisher where this vector's commands run it from.
            target = self.folder(v["publisher"])
            os.makedirs(target.parent, exist_ok=True)
            shutil.copy(SCRIPT, target)
        self.copy = copy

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
            self.assertEqual((v["status"], v["publish"]), routine_commands(v["publisher"], v["home"], v["profile"]), v["home"])
            self.assertEqual(v["finish"], finish_command(v["publisher"], v["home"]), v["home"])
            self.assertIn(v["publisher"], (v["home"] + "/tools/proactive_tasks.py", v["home"] + "/proactive_tasks.py"))
        self.assertEqual({v["publisher"].endswith("/tools/proactive_tasks.py") for v in self.vectors}, {True, False})
        text = " ".join(v["home"] + v["profile"] for v in self.vectors)
        for hostile in (" ", "'", '"', ";", "$(", "`", "&", "|", "*", "?", "<", ">", "\\", "~/"):
            self.assertIn(hostile, text)
        self.assertTrue(any(v["profile"].startswith("-") for v in self.vectors))

    def test_status_command_reaches_the_right_folder_and_runs_nothing_else(self):
        for v in self.vectors:
            home = self.folder(v["home"])
            self.copy(v)
            off = self.sh(self.real(v["status"]))
            self.assertEqual((off.stdout.strip(), off.returncode), ("off", 3), off.stderr)
            switch(home, ON)
            on = self.sh(self.real(v["status"]))
            self.assertEqual((on.stdout.strip(), on.returncode), ("on", 0), on.stderr)
            self.assert_nothing_else_ran()

    def test_publish_command_keeps_every_value_as_one_argument(self):
        for v in self.vectors:
            home = self.folder(v["home"])
            self.copy(v)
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
            self.assertEqual(item["evidence"], [NASTY["<where you saw it: what it says>"]])
            # The last step of a run: the record says it finished and counts what the publisher took.
            finished = self.sh(self.real(v["finish"]))
            self.assertEqual(finished.returncode, 0, finished.stderr)
            run = json.loads((home / "proactive-tasks" / "last-run.json").read_text())
            self.assertEqual((run["published"], run["refused"], run["finished_at"] is not None), (1, 0, True))
            self.assert_nothing_else_ran()

    def test_on_off_restart_and_two_machines(self):
        a, b = self.vectors[1], self.vectors[3]
        home_a, home_b = self.folder(a["home"]), self.folder(b["home"])
        self.copy(a)
        self.copy(b)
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


def app_source(name):
    root = Path(__file__).resolve().parents[1]
    return (root / ("ios/Hermes/Models/ProactiveTask.swift" if name == "swift" else
                    "android/app/src/main/java/app/hermes/android/model/ProactiveTask.kt")).read_text()


def bundled_publisher(name):
    """The publisher exactly as an app carries it."""
    import base64, re
    return base64.b64decode(re.search(r'(?:static let base64|const val BASE64) = "([A-Za-z0-9+/=]+)"', app_source(name)).group(1)).decode()


def normalized(text):
    return text.replace("\r\n", "\n").rstrip(" \t\n\r")


def fingerprint(text):
    data, h = normalized(text).encode(), 0xcbf29ce484222325
    for byte in data:
        h = ((h ^ byte) * 0x100000001b3) & 0xFFFFFFFFFFFFFFFF
    return format(h, "x") + ":" + str(len(data))


class Machine:
    """A machine as the apps reach it: a profile folder, a write call that never creates folders (the
    behaviour that can't be assumed away), and the real publisher. Writes can be made to fail."""

    def __init__(self, home):
        self.home = Path(home)
        self.home.mkdir(parents=True)
        self.failing = set()
        self.settings = (self.home / "proactive-tasks" / "settings.json", self.home / "proactive-tasks-settings.json")

    def write(self, path, text):
        path = Path(path)
        if path in self.failing or not path.parent.is_dir() or path.is_dir():
            return False
        path.write_text(text)
        return True

    def read(self, path):
        """None: missing. False: unreadable. Otherwise the text."""
        path = Path(path)
        if not path.exists():
            return None
        return False if path.is_dir() else path.read_text()

    def says(self):
        """What an app concludes (SuggestionSetting.effective): True, False, or None for can't tell."""
        saw_on = unread = False
        for path in self.settings:
            got = self.read(path)
            if got is None:
                continue
            if got is False:
                unread = True
            elif got == ON:
                saw_on = True
            else:
                return False
        return None if unread else saw_on

    def app_save(self, wanted):
        """The apps' save rule, from the shared write vectors: usual place first, the second place when
        the usual one didn't take it or a second copy exists. Returns what the machine then says."""
        text = ON if wanted else OFF
        second_exists = self.read(self.settings[1]) is not None
        saved = self.write(self.settings[0], text)
        rule = {(v["canonical_saved"], v["second_exists"]): v["write_second"] for v in json.loads(SETTING_VECTORS.read_text())["write"]}
        if rule[(saved, second_exists)]:
            self.write(self.settings[1], text)
        return self.says()

    def publisher_says(self):
        return cli(self.home, "--status").stdout.strip() == "on"

    def can_publish(self, id):
        return cli(self.home, id=id).returncode == 0


SETTING_VECTORS = Path(__file__).resolve().parent / "suggestion_setting_vectors.json"


class SettingVectorsTest(unittest.TestCase):
    """The shared read vectors (the Swift and Kotlin tests pin SuggestionSetting.effective to them), put on
    disk and answered by the real publisher."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.vectors = json.loads(SETTING_VECTORS.read_text())

    def place(self, path, value):
        if value is None:
            return
        if isinstance(value, dict):
            path.mkdir(parents=True)      # there, but not readable as a file
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(value)

    def test_publisher_agrees_with_every_vector_and_fails_closed(self):
        self.assertGreaterEqual(len(self.vectors["read"]), 20)
        for i, v in enumerate(self.vectors["read"]):
            m = Machine(Path(self.temp.name) / str(i))
            self.place(m.settings[0], v["canonical"])
            self.place(m.settings[1], v["fallback"])
            self.assertEqual(is_enabled(m.home), v["publisher"], v["why"])
            self.assertEqual(m.publisher_says(), v["publisher"], v["why"])
            self.assertEqual(m.can_publish("x"), v["publisher"], v["why"])
            # The simulator used below reads the way the vectors say the apps do.
            self.assertEqual(m.says(), v["app"], v["why"])
            # The apps show on only when the publisher would publish, and the publisher never publishes
            # when the apps would show anything else.
            self.assertEqual(v["app"] is True, v["publisher"], v["why"])

    def test_nothing_but_explicit_agreement_is_on(self):
        on = [v for v in self.vectors["read"] if v["publisher"]]
        self.assertEqual(sorted(((v["canonical"], v["fallback"]) for v in on), key=str), sorted([(ON, None), (None, ON), (ON, ON)], key=str))


class MachineSetupScenariosTest(unittest.TestCase):
    """Turning machines on and off the way the apps do, against the real publisher."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.m = Machine(Path(self.temp.name) / "home")

    def assert_off(self, id):
        self.assertFalse(self.m.publisher_says())
        self.assertFalse(self.m.can_publish(id))

    def test_fresh_machine_then_opt_out_leaves_no_copy_saying_on(self):
        m = self.m
        # No folder yet: the usual place can't take the switch, the second one does.
        self.assertIs(m.app_save(True), True)
        self.assertFalse(m.settings[0].exists())
        self.assertTrue(m.publisher_says() and m.can_publish("first"))
        # Publishing made the folder. Opt-out now lands in both places.
        self.assertIs(m.app_save(False), False)
        self.assertEqual((m.read(m.settings[0]), m.read(m.settings[1])), (OFF, OFF))
        self.assert_off("second")
        # Losing either copy afterwards still leaves the machine off.
        os.remove(m.settings[0])
        self.assert_off("third")

    def test_opt_out_survives_a_failed_second_write(self):
        m = self.m
        m.app_save(True)
        m.can_publish("first")
        m.failing = {m.settings[1]}
        # The second copy still says on, but the usual one now says off: off wins.
        self.assertIs(m.app_save(False), False)
        self.assertEqual(m.read(m.settings[1]), ON)
        self.assert_off("second")
        # Retry once the write works: no copy says on any more.
        m.failing = set()
        self.assertIs(m.app_save(False), False)
        self.assertEqual((m.read(m.settings[0]), m.read(m.settings[1])), (OFF, OFF))

    def test_opt_out_when_only_the_second_place_can_be_written(self):
        m = self.m
        m.app_save(True)
        m.can_publish("first")
        m.failing = {m.settings[0]}
        self.assertIs(m.app_save(False), False)
        self.assert_off("second")

    def test_opt_out_that_cannot_be_written_anywhere_is_not_reported_as_off(self):
        m = self.m
        m.app_save(True)
        m.failing = set(m.settings)
        self.assertIs(m.app_save(False), True)      # still on, and the apps say so
        self.assertTrue(m.publisher_says())

    def test_turning_on_over_a_stale_off_copy_needs_both_writes(self):
        m = self.m
        m.write(m.settings[1], OFF)
        (m.home / "proactive-tasks").mkdir()
        m.failing = {m.settings[1]}
        # Partial write: the usual place says on, the stale copy still says off. Not on.
        self.assertIs(m.app_save(True), False)
        self.assert_off("x")
        m.failing = set()
        self.assertIs(m.app_save(True), True)
        self.assertTrue(m.publisher_says() and m.can_publish("y"))

    def test_conflicting_and_malformed_copies_are_off_until_saved_again(self):
        m = self.m
        (m.home / "proactive-tasks").mkdir()
        for first, second in ((ON, OFF), (OFF, ON), ("{broken", ON), (ON, "{broken"), ("", "")):
            m.write(m.settings[0], first)
            m.write(m.settings[1], second)
            self.assertIs(m.says(), False, (first, second))
            self.assert_off("x")
            self.assertIs(m.app_save(True), True)
            self.assertTrue(m.publisher_says())
            self.assertIs(m.app_save(False), False)
            self.assert_off("y")

    def test_a_settings_path_that_cannot_be_read_is_never_on(self):
        m = self.m
        m.settings[0].mkdir(parents=True)           # the usual path exists but isn't a readable file
        self.assertIsNone(m.app_save(True))         # the apps can't confirm, so they don't show on
        self.assertEqual(m.read(m.settings[1]), ON)
        self.assert_off("x")
        # Turning off still works and is definite.
        self.assertIs(m.app_save(False), False)
        self.assert_off("y")

    def test_two_machines_keep_their_own_choice(self):
        a, b = self.m, Machine(Path(self.temp.name) / "other")
        a.app_save(True)
        self.assertTrue(a.publisher_says())
        self.assertFalse(b.publisher_says())
        b.app_save(True)
        a.app_save(False)
        self.assertTrue(b.publisher_says() and b.can_publish("b1"))
        self.assertFalse(a.publisher_says())


class PublisherProvisioningTest(unittest.TestCase):
    """Putting the publisher on a machine the way the apps do: the copy each app carries, written through a
    call that doesn't create folders, then run with the exact commands the routine carries."""

    LEGACY = Path(__file__).resolve().parent / "fixtures" / "proactive_tasks_legacy.py"

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.m = Machine(Path(self.temp.name) / "home")
        self.tools = self.m.home / "tools" / "proactive_tasks.py"
        self.root = self.m.home / "proactive_tasks.py"
        self.bundled = bundled_publisher("swift")

    def installed(self, path):
        got = self.m.read(path)
        return isinstance(got, str) and normalized(got) == normalized(self.bundled)

    def install(self, paths):
        """SuggestionRoutine.Step.install: the first place that takes the file and gives the same file back."""
        for path in paths:
            if self.m.write(path, self.bundled) and self.installed(path):
                return path
        return None

    def run_routine(self, publisher, id, earlier=False):
        status, publish = routine_commands(str(publisher), str(self.m.home), "default")
        # A routine made before evidence existed, which is what an earlier publisher is run by.
        if earlier:
            publish = publish.replace(" --evidence <where you saw it: what it says>", "")
        env = dict(os.environ, HOME=str(self.m.home))
        first = subprocess.run(["/bin/sh", "-c", status], env=env, capture_output=True, text=True)
        for slot, value in dict(NASTY, **{"<stable-event-id>": id}).items():
            publish = publish.replace(slot, shell_quote(value))
        second = subprocess.run(["/bin/sh", "-c", publish], env=env, capture_output=True, text=True)
        return first.stdout.strip(), second.returncode

    def test_both_apps_carry_exactly_the_repo_publisher(self):
        repo = Path(SCRIPT).read_text()
        self.assertEqual(bundled_publisher("swift"), repo)
        self.assertEqual(bundled_publisher("kotlin"), repo)

    def test_known_legacy_fingerprints_are_the_real_earlier_publishers(self):
        import re
        legacy = self.LEGACY.read_text()
        for name in ("swift", "kotlin"):
            source = app_source(name)
            known = set(re.findall(r'"([0-9a-f]{12,16}:\d+)"', source.split("legacyFingerprints")[1].split("\n")[0]))
            self.assertEqual(len(known), 3, name)
            self.assertIn(fingerprint(legacy), known)
            self.assertNotIn(fingerprint(self.bundled), known)
        self.assertEqual(fingerprint("abc"), "e71fa2190541574b:3")
        for commit in ("7368000", "95317fd", "0dde84c"):
            shown = subprocess.run(["git", "--no-optional-locks", "show", commit + ":scripts/proactive_tasks.py"], capture_output=True, text=True)
            if shown.returncode == 0:
                self.assertIn(fingerprint(shown.stdout), known, commit)

    def test_fresh_machine_falls_back_to_the_profile_folder_and_works(self):
        # No tools folder, no settings folder: nothing was ever set up here.
        self.assertEqual(self.install([self.tools, self.root]), self.root)
        self.assertFalse(self.tools.exists())
        self.assertEqual(self.run_routine(self.root, "a"), ("off", 3))
        self.assertIs(self.m.app_save(True), True)
        self.assertEqual(self.run_routine(self.root, "b"), ("on", 0))
        # Opt-out after a fallback install and a fallback switch.
        self.assertIs(self.m.app_save(False), False)
        self.assertEqual(self.run_routine(self.root, "c"), ("off", 3))
        feed = json.loads((self.m.home / "proactive-tasks" / "feed.json").read_text())
        self.assertEqual([t["id"] for t in feed["tasks"]], ["b"])

    def test_tools_folder_is_used_when_it_exists(self):
        self.tools.parent.mkdir()
        self.assertEqual(self.install([self.tools, self.root]), self.tools)
        self.assertFalse(self.root.exists())
        self.m.app_save(True)
        self.assertEqual(self.run_routine(self.tools, "a"), ("on", 0))

    def test_failed_install_changes_nothing_and_a_retry_succeeds(self):
        self.m.failing = {self.tools, self.root}
        self.assertIsNone(self.install([self.tools, self.root]))
        self.assertEqual(sorted(p.name for p in self.m.home.iterdir()), [])
        self.m.failing = set()
        self.assertEqual(self.install([self.tools, self.root]), self.root)

    def test_partial_write_is_not_accepted_as_installed(self):
        self.m.write(self.root, self.bundled[:200])
        self.assertFalse(self.installed(self.root))
        broken = subprocess.run([sys.executable, str(self.root), "--home", str(self.m.home), "--status"], capture_output=True, text=True)
        self.assertNotEqual(broken.stdout.strip(), "on")
        # Writing the whole file again makes it right.
        self.assertEqual(self.install([self.root]), self.root)
        self.assertEqual(self.run_routine(self.root, "a")[0], "off")

    def test_legacy_publisher_ignores_opt_out_until_it_is_replaced(self):
        import shutil
        self.tools.parent.mkdir()
        shutil.copy(self.LEGACY, self.tools)
        self.m.app_save(False)
        # Version mismatch, shown for real: the earlier publisher has no --status and publishes while off.
        self.assertEqual(self.run_routine(self.tools, "leak", earlier=True), ("", 0))
        # It doesn't take the current routine's commands, which is why the routine is replaced with it.
        self.assertEqual(self.run_routine(self.tools, "leak2"), ("", 2))
        self.assertEqual(len(json.loads((self.m.home / "proactive-tasks" / "feed.json").read_text())["tasks"]), 1)
        # The apps recognise it as theirs and replace it in place.
        self.assertEqual(self.install([self.tools]), self.tools)
        self.assertEqual(self.run_routine(self.tools, "after"), ("off", 3))
        self.assertEqual(len(json.loads((self.m.home / "proactive-tasks" / "feed.json").read_text())["tasks"]), 1)
        self.m.app_save(True)
        self.assertEqual(self.run_routine(self.tools, "now"), ("on", 0))


if __name__ == "__main__":
    unittest.main()
