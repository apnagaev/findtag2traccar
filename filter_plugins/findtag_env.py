"""Parse the controller's data file without shell expansion, eval or variable substitution."""
import re
import hashlib
from copy import deepcopy
from urllib.parse import urlsplit

from ansible.errors import AnsibleFilterError

BASE = set("""FT_REPO_URL FT_REF FT_ROOT FT_UID FT_GID FT_WAIT_SECONDS
TRACCAR_URL TRACCAR_METHOD INTERVAL_SECONDS""".split())
PG = set("FT_PG_HOST FT_PG_PORT FT_PG_DATABASE FT_PG_USER FT_PG_PASSWORD FT_PG_SSLMODE".split())
ACCOUNT = re.compile(r"FINDTAG_(USERNAME|PASSWORD|LINKS)(?:_([2-9]|[1-9][0-9]+))?")


def require(test, name):
    if not test:
        raise AnsibleFilterError("Проверьте поле " + name + " в .env")


def parse_env(text):
    data = {}
    numbers = {1}
    for number, line in enumerate(text.splitlines(), 1):
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        key, sep, value = line.partition("=")
        key = key.strip()
        account = ACCOUNT.fullmatch(key)
        require(sep and (account or key in BASE | PG | {"FT_HA"})
                and key not in data and "\0" not in value, f"в строке {number}")
        if account:
            numbers.add(int(account[2] or "1"))
        literal = key == "FT_PG_PASSWORD" or (account and account[1] == "PASSWORD")
        data[key] = value if literal else value.strip()
    for key in sorted(BASE):
        require(key in data and (key == "TRACCAR_URL" or data[key]), key)
    require(re.fullmatch(r"https://github\.com/[\w.-]+/[\w.-]+\.git", data["FT_REPO_URL"]), "FT_REPO_URL")
    require(re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9._/-]*", data["FT_REF"]) and ".." not in data["FT_REF"], "FT_REF")
    root = data["FT_ROOT"]
    require(re.fullmatch(r"(?:/[a-zA-Z0-9][\w.-]*){2,}", root), "FT_ROOT")
    for key, low, high in (("FT_UID", 1, 2147483647), ("FT_GID", 1, 2147483647),
                           ("INTERVAL_SECONDS", 60, 18000), ("FT_WAIT_SECONDS", 60, 3600)):
        v = data[key]
        require(re.fullmatch("[1-9][0-9]{0,9}", v) and low <= int(v) <= high, key)
    require(data["TRACCAR_METHOD"] in ("POST", "GET"), "TRACCAR_METHOD")
    ids, refs, users = set(), set(), set()
    accounts = {}
    for number in sorted(numbers):
        suffix = "" if number == 1 else "_" + str(number)
        user, password, links = ["FINDTAG_" + k + suffix for k in ("USERNAME", "PASSWORD", "LINKS")]
        require(data.get(user), user)
        require(data.get(password), password)
        require(links in data, links)
        login = data[user].casefold()
        require(login not in users, user + " (повтор аккаунта)")
        users.add(login)
        lines = []
        if data[links]:
            for pair in data[links].split(","):
                ref, _, device = pair.strip().partition(":")
                require(re.fullmatch("[a-f0-9]{64}", ref) and re.fullmatch("[a-zA-Z0-9_-]{1,64}", device), links)
                require(ref not in refs and device.lower() not in ids, links + " (повтор метки или ID)")
                refs.add(ref)
                ids.add(device.lower())
                lines.append(ref + "\t" + device + "\n")
        tail = "" if number == 1 else str(number)
        accounts[str(number)] = dict(
            service="findtag" + tail, state="state" + ("-" + tail if tail else ""),
            config="config" + ("/" + tail if tail else ""),
            credentials=data[user] + "\n" + data[password] + "\n",
            links_tsv="".join(lines), field=links)
    data["accounts"] = accounts
    data["links_tsv"] = accounts["1"]["links_tsv"]
    data["unlinked"] = [key for key, acc in accounts.items() if not acc["links_tsv"]]
    if data["TRACCAR_URL"] or ids:
        url = data["TRACCAR_URL"]
        require(re.fullmatch(r"https://[A-Za-z0-9._-]+(?::[0-9]+)?(?:/[a-zA-Z0-9._~/-]*)?", url), "TRACCAR_URL")
        try:
            dest = urlsplit(url)
            require(dest.hostname and dest.port != 0 and not dest.hostname.endswith(".invalid"), "TRACCAR_URL")
        except ValueError:
            raise AnsibleFilterError("Проверьте порт в TRACCAR_URL") from None
    data.setdefault("FT_HA", "local")
    require(data["FT_HA"] in {"local", "postgres"}, "FT_HA")
    if data["FT_HA"] == "postgres":
        data.setdefault("FT_PG_PORT", "5432")
        data.setdefault("FT_PG_SSLMODE", "require")
        for key in sorted(PG):
            require(data.get(key), key)
        require(re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9.-]*", data["FT_PG_HOST"]), "FT_PG_HOST")
        require(re.fullmatch(r"[1-9][0-9]{0,4}", data["FT_PG_PORT"])
                and int(data["FT_PG_PORT"]) <= 65535, "FT_PG_PORT")
        require(re.fullmatch(r"[a-zA-Z_][a-zA-Z0-9_-]*", data["FT_PG_DATABASE"]), "FT_PG_DATABASE")
        require(data["FT_PG_SSLMODE"] in {"disable", "require", "verify-full"}, "FT_PG_SSLMODE")
        data["database"] = "".join(data["FT_PG_" + key] + "\n"
                                   for key in ("HOST", "PORT", "DATABASE", "USER", "PASSWORD", "SSLMODE"))
    else:
        require(not PG.intersection(data), "FT_HA (параметры FT_PG_* требуют FT_HA=postgres)")
    return data


def compose_accounts(base, ft, revisions):
    """Expand the versioned service without placing any credentials in Compose."""
    services = {}
    for revision in revisions:
        acc = ft["accounts"][str(revision["item"])]
        svc = deepcopy(base["services"]["findtag"])
        # Only inode numbers and change timestamps, never a digest of a password.
        svc["labels"] = {"biz.nagaev.findtag.files": hashlib.sha256(revision["stdout"].encode()).hexdigest()}
        for mount in svc["volumes"]:
            if mount["target"] == "/state":
                mount["source"] = "./" + acc["state"]
            elif mount["target"].startswith("/run/findtag/"):
                mount["source"] = "./" + acc["config"] + "/" + mount["target"].split("/")[-1]
        if ft["FT_HA"] == "postgres":
            svc["environment"]["FT_HA"] = "postgres"
            svc["volumes"].append(dict(type="bind", source="./config/postgres",
                                       target="/run/findtag/postgres", read_only=True,
                                       bind={"create_host_path": False}))
        services[acc["service"]] = svc
    return dict(name=base["name"], services=services)


class FilterModule:
    def filters(self):
        return {"findtag_env": checked_env, "findtag_compose": compose_accounts}


def checked_env(text):
    try:
        return parse_env(text)
    except AnsibleFilterError as exc:
        return {"validation_error": str(exc)}
