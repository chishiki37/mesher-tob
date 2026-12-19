import json
import tempfile
import unittest
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from proactive_tasks import publish


def task(id="a", priority=50, **kwargs):
    return dict(id=id, title="Review the report", reason="Due soon", context="Draft only",
                source="default", kind="document", priority=priority, ttl_hours=2, **kwargs)


class TasksTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name) / "proactive-tasks"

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


if __name__ == "__main__":
    unittest.main()
