"""Public release policy. Findings contain locations only, never matched text."""
import ipaddress
import json
import os
from pathlib import Path
import re
import socket
import subprocess
import sys
import tempfile


def git(*args):
    return subprocess.check_output(["git", *args], stderr=subprocess.DEVNULL)


def rev(ref):
    return git("rev-parse", "--verify", ref + "^{commit}").decode().strip()


def domains():
    names = {socket.gethostname().split(".")[0], }
    if sys.platform == "darwin":
        for key in ("ComputerName", "LocalHostName"):
            out = subprocess.run(["scutil", "--get", key], capture_output=True)
            if not out.returncode:
                names.add(out.stdout.decode().strip())
    return sorted(re.escape(x) for x in names if len(x) >= 5 and x.lower() not in
                  {"localhost", "runner", "admin", "example", "macbook", "docker"})


RULES = {
    "tailscale": r"(?<![\w-])(?:[\w-]+\.)+ts\.net\b",
    "home": (
        r"/[U]sers/(?!example(?:/|\b(?![-.])))(?!@me/)[\w.-]+|"
        r"(?<![\w.-])/[h]ome/(?!(?:example|user|username|you|yourname|runner|admin|docker)"
        r"(?:/|\b(?![-.])))[\w.-]+"
    ),
    "machine": r"\b(?:mac-mini|macbook(?:-pro|-air)?|imac|desktop|laptop)-[a-z0-9-]+|(?<![\w.])[\w-]+\.local(?:[/:]|\b(?=[\"']))",
    "email": r"(?<![\w.+-])(?!this@)(?![\w.-]+@[23]x\.png\b)(?![\w.+-]+@(?:users\.noreply\.github\.com|example\.invalid)\b)[\w.+-]+@[\w-]+(?:\.[\w-]+)*\.[a-z]{2,}\b",
    "personal": r"(?:@author\b|(?:author|created by|full[ _-]?name|phone|owner|hostname|imię i nazwisko)\s*[:=])\s*[\"']?(?:[A-ZÀ-Ž][a-zà-ž]+ [A-ZÀ-Ž][a-zà-ž]+|\+?\d[\d -]{8,}\d)|(?<!\w)\+48[ -]?\d{3}[ -]?\d{3}[ -]?\d{3}\b",
}
HOSTS = domains()
if HOSTS:
    RULES["owner-host"] = r"(?<![\w-])(?:" + "|".join(HOSTS) + r")(?![\w-])"
RULES = {k: re.compile(v, re.I) for k, v in RULES.items()}
IP = re.compile(r"(?<![\d.])(?:10|100|172|192|169)(?:\.\d{1,3}){3}(?![\d.])")
NETS = [(ipaddress.ip_network(n), k) for n, k in [
    ((0x64400000, 10), "tailscale"),
    ((0x0a000000, 8), "lan"), ((0xac100000, 12), "lan"),
    ((0xc0a80000, 16), "lan"), ((0xa9fe0000, 16), "lan")]]
FORBIDDEN = re.compile(r"(?:^|/)(?:secrets(?:/|$)|\.env(?:\..*)?$|local\.properties$|[^/]*\.(?:jks|keystore|p12|pem|key|db|sqlite|jsonl)(?:$|[.-].*))", re.I)
EXAMPLES = {".env.example", "local.properties.example"}
PLACEHOLDER = re.compile(r"(?:export\s+)?[\w.-]+\s*=\s*(?:<YOUR_[A-Z0-9_]+>|YOUR_[A-Z0-9_]+|PLACEHOLDER|CHANGE_ME)")


def matches(line):
    for category, pattern in RULES.items():
        if pattern.search(line):
            yield category
    for m in IP.finditer(line):
        parts = list(map(int, m[0].split(".")))
        if max(parts) <= 255 and str(ipaddress.ip_address(bytes(parts))) == m[0]:
            address = ipaddress.ip_address(bytes(parts))
            for net, category in NETS:
                if address in net:
                    yield category


def inspect(path, data):
    example = Path(path).name in EXAMPLES
    if FORBIDDEN.search(path) and (not example or "secrets" in path.lower().split("/")):
        yield "forbidden", 0
    if len(data) > 10_000_000:
        yield "size", 0
    for k in matches(path):
        yield k, 0
    valid = False
    if b"\0" in data and not example:
        data = b"\n".join(re.findall(rb"[ -~]{7,}", data))
    for n, raw in enumerate(data.split(b"\n"), 1):
        line = raw.decode("utf-8", "replace").strip()
        for k in matches(line):
            yield k, n
        if example and line and not line.startswith(("#", "!")):
            valid = True
            if not PLACEHOLDER.fullmatch(line):
                yield "placeholder", n
    if example and not valid:
        yield "placeholder", 0


def entries(commit):
    raw = git("ls-tree", "-rz", commit) if commit else git("ls-files", "-sz")
    for record in raw.split(b"\0")[:-1]:
        info, name = record.split(b"\t", 1)
        mode, kind, oid = info.split()
        if not commit:
            oid, stage = kind, oid
            if stage != b"0":
                raise ValueError()
        if mode == b"160000":
            raise ValueError()
        yield os.fsdecode(name), oid.decode()


def scan():
    os.umask(0o077)
    if git("rev-parse", "--is-shallow-repository").strip() != b"false":
        raise ValueError()
    base = rev("refs/remotes/origin/main")
    tips = {rev("HEAD")}
    if sys.argv[1:] == ["--pre-push"]:
        for row in sys.stdin:
            ref, oid, remote, old = row.split()
            if oid.strip("0"):
                if not re.fullmatch("[a-f0-9]{40,64}", oid) or rev(oid) != oid:
                    raise ValueError()
                tips.add(oid)
    elif sys.argv[1:]:
        raise ValueError()
    commits = git("rev-list", "--reverse", "--topo-order", *sorted(tips), "^"+base).decode().split()
    hits = set()
    seen = set()
    batch = subprocess.Popen(["git","cat-file","--batch"],stdin=subprocess.PIPE,stdout=subprocess.PIPE)
    def blob(oid):
        batch.stdin.write(oid.encode()+b"\n")
        batch.stdin.flush()
        key, kind, size = batch.stdout.readline().split()
        if kind != b"blob" or key.decode() != oid:
            raise ValueError()
        data = batch.stdout.read(int(size))
        if batch.stdout.read(1) != b"\n":
            raise ValueError()
        return data
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        tree = root / "tree"
        tree.mkdir()
        def add(source, path, data):
            for category, line in inspect(path, data):
                hits.add((source, path, line, category))
        for path, oid in entries(None):
            data = blob(oid)
            add("index", path, data)
            target = tree / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
            file = Path(path)
            if file.is_symlink():
                work = os.fsencode(os.readlink(path))
            elif file.is_file():
                work = file.read_bytes()
            elif file.exists():
                raise ValueError()
            else:
                continue
            if data != work:
                add("worktree", path, work)
                extra = root / "work" / path
                extra.parent.mkdir(parents=True, exist_ok=True)
                extra.write_bytes(work)
        for commit in commits:
            meta = git("show", "-s", "--format=%an%n%ae%n%cn%n%ce%n%B", commit)
            add(commit, "COMMIT", meta)
            for i, val in enumerate(meta.splitlines()[:4]):
                if not (val == b"Kona1237" if i%2 == 0 else
                        re.fullmatch(rb"(?:\d+\+)?Kona1237@users\.noreply\.github\.com", val, re.I)):
                    hits.add((commit, "COMMIT", i+1, "identity"))
            for path, oid in entries(commit):
                if (path, oid) not in seen:
                    seen.add((path, oid))
                    add(commit, path, blob(oid))
        batch.stdin.close()
        if batch.wait():
            raise ValueError()
        setting = subprocess.run(["git", "config", "--get", "publicSafety.gitleaks"], capture_output=True)
        exe = setting.stdout.decode().strip() or "gitleaks"
        env = {k:v for k,v in os.environ.items() if not k.startswith("GITLEAKS_")}
        config = root / "rules.toml"
        config.write_text("[extend]\nuseDefault = true\n")
        for label, args in [("index", ["dir", str(tree)]), ("worktree", ["dir", str(root/"work")]),
                            ("history", ["git", os.getcwd(), "--log-opts=--full-history -m "+" ".join(sorted(tips))+" ^"+base])]:
            if label == "worktree" and not (root/"work").exists():
                continue
            report = root / (label+".json")
            rc = subprocess.run([exe, *args, "--config", str(config), "--ignore-gitleaks-allow",
                "--gitleaks-ignore-path", str(root/"none"), "--redact=100", "--exit-code=19",
                "--report-format=json", "--report-path", str(report)], cwd=os.getcwd() if label == "history" else root, env=env,
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode
            found = json.loads(report.read_text())
            if rc != (19 if found else 0):
                raise ValueError()
            print("gitleaks", label, len(found))
            for x in found:
                hits.add((x.get("Commit") or label, x["File"], x["StartLine"], "gitleaks/"+x["RuleID"]))
    for source, path, line, category in sorted(hits):
        safe = "[redacted]" if list(matches(path)) else path
        print(source, json.dumps(safe, ensure_ascii=True), line, category)
    print("FAIL" if hits else "PASS", len(hits), "commits", len(commits))
    return int(bool(hits))


if __name__ == "__main__":
    try:
        sys.exit(scan())
    except Exception as error:
        print("FAIL incomplete scan", type(error).__name__, file=sys.stderr)
        sys.exit(2)
