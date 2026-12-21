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

    def test_many_accounts(self):
        main = sample(FINDTAG_LINKS="a"*64 + ":007", TRACCAR_URL="https://geo.example.org")
        other = "FINDTAG_USERNAME_2=friend\nFINDTAG_PASSWORD_2=" + SECRET + "\nFINDTAG_LINKS_2="
        env = checked_env(main + other + "\n")
        self.assertEqual(env["unlinked"], ["2"])
        self.assertEqual(env["accounts"]["2"]["credentials"], "friend\n" + SECRET + "\n")
        self.assertEqual(env["accounts"]["1"]["state"], "state")
        self.assertEqual(env["accounts"]["2"]["state"], "state-2")
        env = checked_env(main + other + "b"*64 + ":tag02\n")
        self.assertEqual(env["unlinked"], [])
        self.assertEqual(env["accounts"]["2"]["links_tsv"], "b"*64 + "\ttag02\n")
        for bad in (other + "b"*64 + ":007", other + "a"*64 + ":other",
                    other.replace("friend", "TEST@example.invalid"),
                    other.replace("_2", "_1"), "FINDTAG_USERNAME_2=foo"):
            self.assertEqual(set(checked_env(main + bad)), {"validation_error"})

    def test_postgres(self):
        pg = ("FT_HA=postgres\nFT_PG_HOST=db.test\nFT_PG_DATABASE=ft\n"
              "FT_PG_USER=ft\nFT_PG_PASSWORD=" + SECRET + "\n")
        env = checked_env(sample() + pg)
        self.assertEqual(env["database"], "db.test\n5432\nft\nft\n" + SECRET + "\nrequire\n")
        for bad in (pg.replace("postgres", "local"), pg.replace("db.test", "db.test/options"),
                    pg + "FT_PG_PORT=0", pg + "FT_PG_SSLMODE=prefer", "FT_HA=postgres\n"):
            self.assertEqual(set(checked_env(sample() + bad)), {"validation_error"})

    def test_compose_separation(self):
        import yaml
        from filter_plugins.findtag_env import compose_accounts
        cfg = sample(FINDTAG_LINKS="a"*64 + ":007", TRACCAR_URL="https://geo.example.org")
        cfg += ("FINDTAG_USERNAME_2=friend\nFINDTAG_PASSWORD_2=" + SECRET + "\nFINDTAG_LINKS_2="
                + "b"*64 + ":008\nFT_HA=postgres\nFT_PG_HOST=db.test\nFT_PG_DATABASE=ft\n"
                "FT_PG_USER=ft\nFT_PG_PASSWORD=" + SECRET + "\n")
        base = yaml.safe_load((ROOT / "compose.yaml").read_text())
        env = checked_env(cfg)
        result = compose_accounts(base, env, [{"item": n, "stdout": n} for n in ("1","2")])
        self.assertNotIn(SECRET, str(result))
        self.assertNotIn("friend", str(result))
        self.assertNotIn("007", str([s["environment"] for s in result["services"].values()]))
        services = result["services"]
        self.assertEqual(set(services), {"findtag", "findtag2"})
        for name, prefix, state in [("findtag","./config","./state"),("findtag2","./config/2","./state-2")]:
            svc = services[name]
            self.assertEqual(svc["environment"]["FT_HA"], "postgres")
            self.assertEqual([v["source"] for v in svc["volumes"]],
                             [prefix+"/account",prefix+"/links.tsv",state,"./config/postgres"])
        self.assertNotIn("FT_HA", base["services"]["findtag"]["environment"])
