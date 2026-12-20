"""Run with python3 -m unittest discover -s tests on the Ansible controller."""
import unittest
from pathlib import Path
from filter_plugins.findtag_env import checked_env

ROOT = Path(__file__).resolve().parents[1]
SECRET = "demo+# $ {{text}} % = 'a'  "


def sample(**changes):
    defaults = {"FINDTAG_USERNAME": "test@example.invalid", "FINDTAG_PASSWORD": SECRET}
    defaults.update(changes)
    lines = []
    for line in (ROOT / ".env.example").read_text().splitlines():
        key = line.partition("=")[0]
        lines.append(key + "=" + defaults[key] if key in defaults else line)
    return "\r\n".join(lines) + "\r\n"


class ConfigTest(unittest.TestCase):
    def test_literal_and_discovery(self):
        env = checked_env(sample())
        self.assertEqual(env["FINDTAG_PASSWORD"], SECRET)
        self.assertEqual(env["links_tsv"], "")

    def test_mapping(self):
        a, b = "a" * 64, "b" * 64
        env = checked_env(sample(FINDTAG_LINKS=a + ":007, " + b + ":Tag_12",
                                 TRACCAR_URL="https://geo.example.org/osmand/"))
        self.assertEqual(env["links_tsv"], a + "\t007\n" + b + "\tTag_12\n")

    def test_bad_values_are_not_returned(self):
        a, b = "a" * 64, "b" * 64
        cases = [
            sample(FINDTAG_USERNAME=""), sample(FINDTAG_PASSWORD=""),
            sample(FT_UID="0"), sample(FT_ROOT="/root/../etc"),
            sample(INTERVAL_SECONDS="30"), sample(FT_REF="--upload-pack"),
            sample(FT_REPO_URL="https://user:pass@github.com/org/repo.git"),
            sample() + "FINDTAG_PASSWORD=something\n",
            sample(TRACCAR_URL="https://test.invalid/?token=test"),
            sample(TRACCAR_URL="http://test.example.org"),
            sample(FINDTAG_LINKS=a + ":123"),
            sample(TRACCAR_URL="https://geo.example.org", FINDTAG_LINKS=a + ":A," + b + ":a"),
            sample(TRACCAR_URL="https://geo.example.org", FINDTAG_LINKS=a + ":1," + a + ":2"),
            sample(TRACCAR_URL="https://geo.example.org", FINDTAG_LINKS="short:AB"),
        ]
        for data in cases:
            result = checked_env(data)
            self.assertEqual(set(result), {"validation_error"})
            self.assertNotIn(SECRET, str(result))
