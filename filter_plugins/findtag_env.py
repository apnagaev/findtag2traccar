"""Parse the controller's data file without shell expansion, eval or variable substitution."""
import re
from urllib.parse import urlsplit

from ansible.errors import AnsibleFilterError

KEYS = set("""FT_REPO_URL FT_REF FT_ROOT FT_UID FT_GID FT_WAIT_SECONDS
FINDTAG_USERNAME FINDTAG_PASSWORD FINDTAG_LINKS TRACCAR_URL TRACCAR_METHOD
INTERVAL_SECONDS""".split())


def require(test, name):
    if not test:
        raise AnsibleFilterError("Проверьте поле " + name + " в .env")


def parse_env(text):
    data = {}
    for number, line in enumerate(text.splitlines(), 1):
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        key, sep, value = line.partition("=")
        key = key.strip()
        require(sep and key in KEYS and key not in data and "\0" not in value, f"в строке {number}")
        data[key] = value if key == "FINDTAG_PASSWORD" else value.strip()
    for key in sorted(KEYS):
        require(key in data and (key in ("FINDTAG_LINKS", "TRACCAR_URL") or data[key]), key)
    require(re.fullmatch(r"https://github\.com/[\w.-]+/[\w.-]+\.git", data["FT_REPO_URL"]), "FT_REPO_URL")
    require(re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9._/-]*", data["FT_REF"]) and ".." not in data["FT_REF"], "FT_REF")
    root = data["FT_ROOT"]
    require(re.fullmatch(r"(?:/[a-zA-Z0-9][\w.-]*){2,}", root), "FT_ROOT")
    for key, low, high in (("FT_UID", 1, 2147483647), ("FT_GID", 1, 2147483647),
                           ("INTERVAL_SECONDS", 60, 18000), ("FT_WAIT_SECONDS", 60, 3600)):
        v = data[key]
        require(re.fullmatch("[1-9][0-9]{0,9}", v) and low <= int(v) <= high, key)
    require(data["TRACCAR_METHOD"] in ("POST", "GET"), "TRACCAR_METHOD")
    if data["TRACCAR_URL"] or data["FINDTAG_LINKS"]:
        url = data["TRACCAR_URL"]
        require(re.fullmatch(r"https://[A-Za-z0-9._-]+(?::[0-9]+)?(?:/[a-zA-Z0-9._~/-]*)?", url), "TRACCAR_URL")
        try:
            dest = urlsplit(url)
            require(dest.hostname and dest.port != 0 and not dest.hostname.endswith(".invalid"), "TRACCAR_URL")
        except ValueError:
            raise AnsibleFilterError("Проверьте порт в TRACCAR_URL") from None
    ids, refs = set(), set()
    lines = []
    if data["FINDTAG_LINKS"]:
        for pair in data["FINDTAG_LINKS"].split(","):
            ref, _, device = pair.strip().partition(":")
            require(re.fullmatch("[a-f0-9]{64}", ref) and re.fullmatch("[a-zA-Z0-9_-]{1,64}", device), "FINDTAG_LINKS")
            require(ref not in refs and device.lower() not in ids, "FINDTAG_LINKS (повтор)")
            refs.add(ref)
            ids.add(device.lower())
            lines.append(ref + "\t" + device + "\n")
    data["links_tsv"] = "".join(lines)
    return data


class FilterModule:
    def filters(self):
        return {"findtag_env": checked_env}


def checked_env(text):
    try:
        return parse_env(text)
    except AnsibleFilterError as exc:
        # Keep the error message independent of the actual credential values.
        return {"validation_error": str(exc)}
