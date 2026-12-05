#!/usr/bin/env python3
"""Builds index.json for fatyzzz Launcher and publishes it to the `index` release of fatyzzz/fatyzzz-tools.

The launcher reads this one file (a release download, not counted against GitHub's API limit) instead of asking
the API about every source on every start. It holds what the launcher would ask the API for: the author's source
list, the repositories found by topic, and per repository its card info, releases (with assets) and file tree.

Python 3 standard library only; runs on Windows and Linux. Token: GH_TOKEN, GITHUB_TOKEN, or `gh auth token`.

  python build_index.py             build, upload when changed (or when the published one is over 3 hours old)
  python build_index.py --dry-run   build into --out only; no token needed (without one, repos that don't fit
                                    into the 60 requests an hour are left out)

Exit codes: 0 done (uploaded or unchanged), 1 error, 2 no token, 3 API requests running low (old index kept),
4 another run holds the lock.
"""
import argparse
import gzip
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

FORMAT = 1
PUBLISH_REPO = "fatyzzz/fatyzzz-tools"
TAG = "index"
LIST_REPO = "arius77R/bitwig-mods-list"
TOPICS = {"patchbay-mod": "mods", "patchbay-devices": "devices", "patchbay-themes": "themes"}
# Sources.BUILTIN in the launcher, plus the launcher itself (its self-update reads the latest release)
BUILTIN = [("patchbay", "fatyzzz/Patchbay"), ("mods", "fatyzzz/fatyzzz-tools"), ("mods", "shaboogen-dev/Mods"),
           ("mods", "polarity/bitwig-mods"), ("devices", "polarity/bitwig-devices"), ("themes", "csabacsaba/bw6themes"),
           ("launcher", "fatyzzz/fatyzzz-launcher")]
RELEASE_PAGES, PAGE = 5, 100  # Mods.MAX_PAGES / Mods.PAGE
LIST_LINKS = 40  # Themes.LIST_LINKS
REFRESH_AFTER = 3 * 3600  # re-upload unchanged data this often: the launcher distrusts an index older than 6 hours
RESERVE = 100  # with a token, stop when fewer API requests than this are left this hour
LOCK_STALE = 2 * 3600
API = "https://api.github.com"


class RateLow(Exception):
    pass


def log(msg):
    print(datetime.now().strftime("%Y-%m-%d %H:%M:%S"), msg, flush=True)


class GitHub:
    def __init__(self, token, reserve):
        self.token, self.reserve = token, reserve
        self.remaining, self.calls = None, 0

    def request(self, url, data=None, method=None, headers=None, raw=False):
        """(status, body, headers); retries network errors and 5xx 3 times; 404 comes back as status 404."""
        api = url.startswith(API) or url.startswith("https://uploads.github.com")
        if api and self.remaining is not None and self.remaining <= self.reserve and "/rate_limit" not in url:
            raise RateLow(f"{self.remaining} API requests left this hour")
        h = {"User-Agent": "fatyzzz-index", "Accept": "application/vnd.github+json"} if api else {"User-Agent": "fatyzzz-index"}
        if api and self.token:
            h["Authorization"] = "Bearer " + self.token
        h.update(headers or {})
        for attempt in range(3):
            req = urllib.request.Request(url, data=data, method=method, headers=h)
            try:
                with urllib.request.urlopen(req, timeout=60) as r:
                    status, body, rh = r.status, r.read(), r.headers
            except urllib.error.HTTPError as e:
                status, body, rh = e.code, e.read(), e.headers
            except (urllib.error.URLError, TimeoutError, ConnectionError) as e:
                if attempt == 2:
                    raise
                log(f"  retry {url}: {e}")
                time.sleep(5 * (attempt + 1))
                continue
            if api:
                self.calls += 1
                if rh.get("X-RateLimit-Remaining") is not None and "/search/" not in url:
                    self.remaining = int(rh["X-RateLimit-Remaining"])
            if status in (403, 429) and (rh.get("X-RateLimit-Remaining") == "0" or status == 429):
                raise RateLow(f"rate limited at {url}")
            if status >= 500 and attempt < 2:
                log(f"  retry {url}: HTTP {status}")
                time.sleep(5 * (attempt + 1))
                continue
            if status >= 400 and status not in (404, 409):  # 409: an empty repository has no tree
                raise RuntimeError(f"HTTP {status} {method or 'GET'} {url}: {body[:300]!r}")
            return status, body if raw else (json.loads(body) if body and status < 400 else None), rh
        raise RuntimeError("unreachable")

    def get(self, path):
        status, body, _ = self.request(API + path)
        return None if status >= 400 else body


def repo_info(m):
    """The fields Sources.repoInfo reads, in the API's shape."""
    lic = m.get("license") or {}
    return {"owner": {"login": (m.get("owner") or {}).get("login")}, "description": m.get("description"),
            "pushed_at": m.get("pushed_at"), "stargazers_count": m.get("stargazers_count", 0),
            "license": {"spdx_id": lic.get("spdx_id")} if lic else None}


def release(r):
    """The fields Mods.parseCatalog, PatchbayLauncher.parseReleases and SelfUpdate read."""
    return {"tag_name": r["tag_name"], "html_url": r["html_url"], "published_at": r.get("published_at"),
            "prerelease": r.get("prerelease", False), "body": r.get("body"),
            "assets": [{"name": a["name"], "browser_download_url": a["browser_download_url"], "digest": a.get("digest"),
                        "created_at": a.get("created_at"), "download_count": a.get("download_count", 0)} for a in r.get("assets", [])]}


def releases(gh, repo):
    out = []
    for page in range(1, RELEASE_PAGES + 1):
        got = gh.get(f"/repos/{repo}/releases?per_page={PAGE}&page={page}")
        if got is None:
            return None
        # drafts are private; the index release itself would change with every download
        out += [release(r) for r in got if not r.get("draft") and not (repo == PUBLISH_REPO and r["tag_name"] == TAG)]
        if len(got) < PAGE:
            break
    return out


def tree(gh, repo):
    """The blobs of the default branch: what Devices/Themes.parseTree and Mods.modFolders read."""
    t = gh.get(f"/repos/{repo}/git/trees/HEAD?recursive=1")
    if t is None:
        return None
    return {"truncated": t.get("truncated", False),
            "tree": [{"path": e["path"], "type": "blob", "sha": e["sha"], "size": e.get("size", 0)} for e in t.get("tree", []) if e.get("type") == "blob"]}


def linked_repos(readme, me):
    """Themes.linkedRepos: the GitHub repositories a README links to, each once, without the list itself."""
    out = []
    for owner, name in re.findall(r"github\.com/([A-Za-z0-9-]{1,39})/([A-Za-z0-9._-]{1,100})", readme):
        if len(out) >= LIST_LINKS:
            break
        name = re.sub(r"[.]+$", "", re.sub(r"\.git$", "", name))
        r = f"{owner}/{name}"
        if name and r.lower() != me.lower() and r not in out:
            out.append(r)
    return out


def raw(gh, repo, path):
    status, body, _ = gh.request(f"https://raw.githubusercontent.com/{repo}/HEAD/{path}", raw=True)
    return None if status == 404 else body.decode("utf-8", "replace")


def build(gh, strict):
    """The index; strict: a repo that doesn't fit into the rate limit fails the run, else it is left out."""
    index = {"format": FORMAT, "generated_at": None, "list": None, "topics": {}, "repos": {}}
    text = raw(gh, LIST_REPO, "sources.json")
    index["list"] = json.loads(text) if text else None
    wanted = {}  # repo (lower case) -> (repo, set of groups)

    def want(group, repo):
        wanted.setdefault(repo.lower(), (repo, set()))[1].add(group)

    for group, repo in BUILTIN:
        want(group, repo)
    for s in (index["list"] or {}).get("sources", []):
        if s.get("group") in ("mods", "devices", "themes") and s.get("repo"):
            want(s["group"], s["repo"])
    for topic, group in TOPICS.items():
        found = gh.get(f"/search/repositories?q=topic:{topic}&sort=updated&per_page=100") or {"items": []}
        items = [{"full_name": i["full_name"], "description": i.get("description"), "archived": i.get("archived", False),
                  "fork": i.get("fork", False)} for i in found.get("items", [])]
        index["topics"][topic] = {"items": items}
        for i in items:
            if not i["archived"] and not i["fork"]:
                want(group, i["full_name"])

    def one(repo, groups):
        entry = {}
        if groups & {"mods", "devices", "themes", "patchbay"}:
            m = gh.get(f"/repos/{repo}")
            if m is None:
                return None  # gone: the launcher asks itself and learns it is gone
            entry["info"] = repo_info(m)
            repo = m["full_name"]
        if groups & {"mods", "patchbay", "launcher"}:
            entry["releases"] = releases(gh, repo)
        if groups & {"mods", "devices", "themes", "linked"}:
            entry["tree"] = tree(gh, repo)
        return repo, entry

    def add(repo, groups):
        try:
            got = one(repo, groups)
        except RateLow as e:
            if strict:
                raise
            log(f"  left out {repo}: {e}")
            return None
        if got:
            index["repos"][got[0]] = got[1]
        return got

    lists = []
    builtin = {r.lower() for _, r in BUILTIN}  # first, so a run short of requests still has them
    for repo, groups in sorted(wanted.values(), key=lambda x: (x[0].lower() not in builtin, x[0].lower())):
        got = add(repo, groups)
        t = got and got[1].get("tree")
        if "themes" in groups and t and not any(e["path"].lower().endswith(".bte") for e in t["tree"]):
            lists.append(got[0])
    # a theme list repository (no themes of its own): the launcher reads the trees of the repositories its README links to
    for repo in lists:
        t = index["repos"][repo]["tree"]
        readme = next((e["path"] for e in t["tree"] if "/" not in e["path"] and re.fullmatch(r"readme(\.md|\.markdown|\.txt)?", e["path"].lower())), None)
        text = readme and raw(gh, repo, readme)
        for linked in linked_repos(text or "", repo):
            if linked.lower() not in {k.lower() for k in index["repos"]}:
                add(linked, {"linked"})
    return index


def write(index, out):
    out.mkdir(parents=True, exist_ok=True)
    data = json.dumps(index, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    (out / "index.json.tmp").write_bytes(data)
    os.replace(out / "index.json.tmp", out / "index.json")
    with open(out / "index.json.gz.tmp", "wb") as f, gzip.GzipFile(fileobj=f, mode="wb", mtime=0) as z:
        z.write(data)
    os.replace(out / "index.json.gz.tmp", out / "index.json.gz")
    return data


def digest(index):
    """What changed, apart from the time it was made and download counts (those go out with the REFRESH_AFTER upload)."""
    def strip(x):
        if isinstance(x, dict):
            return {k: strip(v) for k, v in x.items() if k not in ("generated_at", "download_count")}
        return [strip(v) for v in x] if isinstance(x, list) else x
    return hashlib.sha256(json.dumps(strip(index), sort_keys=True).encode()).hexdigest()[:16]


def validate(index):
    assert index["format"] == FORMAT and index["generated_at"], "format and generated_at"
    for group, repo in BUILTIN:
        assert any(k.lower() == repo.lower() for k in index["repos"]), f"built-in source {repo} missing"
    assert index["topics"] and all("items" in t for t in index["topics"].values()), "topics"


def upload(gh, out, rel, label):
    if rel is None:
        log("creating the index release")
        _, rel, _ = gh.request(f"{API}/repos/{PUBLISH_REPO}/releases", method="POST", headers={"Content-Type": "application/json"}, data=json.dumps({
            "tag_name": TAG, "name": "Index for fatyzzz Launcher", "prerelease": True, "make_latest": "false",
            "body": "index.json: the source list, topic search, repository info, releases and file trees fatyzzz Launcher reads, "
                    "rebuilt every hour so the launcher doesn't use up GitHub's API limit. Not a release of the tools."}).encode())
    upload_url = rel["upload_url"].split("{")[0]
    assets = {a["name"]: a for a in rel.get("assets", [])}
    for name, kind in (("index.json", "application/json"), ("index.json.gz", "application/gzip")):
        # upload under a new name, then swap: the published file is missing for a moment only
        new = name + ".new"
        if new in assets:
            gh.request(assets[new]["url"], method="DELETE")
        _, asset, _ = gh.request(f"{upload_url}?name={new}", method="POST", data=(out / name).read_bytes(), headers={"Content-Type": kind})
        if name in assets:
            gh.request(assets[name]["url"], method="DELETE")
        # the label carries the digest, so the next run sees what is published without downloading it
        gh.request(asset["url"], method="PATCH", data=json.dumps({"name": name, "label": f"{name} ({label})"}).encode(), headers={"Content-Type": "application/json"})
        log(f"uploaded {name} ({(out / name).stat().st_size} bytes)")


def token():
    for name in ("GH_TOKEN", "GITHUB_TOKEN"):
        if os.environ.get(name, "").strip():
            return os.environ[name].strip()
    gh = shutil.which("gh")
    if gh:
        try:
            t = subprocess.run([gh, "auth", "token"], capture_output=True, text=True, timeout=10).stdout.strip()
            return t or None
        except (OSError, subprocess.SubprocessError):
            return None
    return None


def lock(path):
    """A lock file that works on Windows too; one left by a run that died is taken over after LOCK_STALE."""
    for _ in range(2):
        try:
            fd = os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY)
            os.write(fd, str(os.getpid()).encode())
            os.close(fd)
            return True
        except FileExistsError:
            try:
                if time.time() - path.stat().st_mtime < LOCK_STALE:
                    return False
                log("taking over a stale lock")
                path.unlink()
            except FileNotFoundError:
                pass
    return False


def main():
    p = argparse.ArgumentParser(description="Build and publish index.json for fatyzzz Launcher")
    p.add_argument("--dry-run", action="store_true", help="build into --out only, don't upload; works without a token")
    p.add_argument("--out", type=Path, default=Path(__file__).resolve().parent / "out", help="where index.json goes (default: out next to the script)")
    p.add_argument("--force", action="store_true", help="upload even when nothing changed")
    a = p.parse_args()
    t = token()
    if not t and not a.dry_run:
        log("no token: set GH_TOKEN (or use --dry-run)")
        return 2
    a.out.mkdir(parents=True, exist_ok=True)
    lock_file = a.out / "build_index.lock"
    if not lock(lock_file):
        log("another run holds the lock; nothing to do")
        return 4
    try:
        gh = GitHub(t, RESERVE if t else 0)
        limits = gh.get("/rate_limit")["resources"]
        gh.remaining = limits["core"]["remaining"]
        log(f"start: {gh.remaining} API requests left, {limits['search']['remaining']} searches, token: {'yes' if t else 'no'}")
        if t and gh.remaining < 3 * RESERVE:
            log("too few API requests left this hour; the old index stays")
            return 3
        started = time.time()
        index = build(gh, strict=not a.dry_run)
        index["generated_at"] = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
        validate(index)
        data = write(index, a.out)
        log(f"built {len(index['repos'])} repositories, {len(data)} bytes ({(a.out / 'index.json.gz').stat().st_size} gzipped), "
            f"{gh.calls} API requests, {time.time() - started:.0f} s")
        if a.dry_run:
            log(f"dry run: {a.out / 'index.json'}")
            return 0
        rel = gh.get(f"/repos/{PUBLISH_REPO}/releases/tags/{TAG}")
        label = digest(index)
        old = next((x for x in (rel or {}).get("assets", []) if x["name"] == "index.json"), None)
        if old and not a.force and old.get("label") == f"index.json ({label})":
            age = time.time() - datetime.strptime(old["updated_at"], "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc).timestamp()
            if age < REFRESH_AFTER:
                log(f"unchanged (uploaded {age / 60:.0f} min ago); not uploaded")
                return 0
        upload(gh, a.out, rel, label)
        log(f"done, {gh.remaining} API requests left")
        return 0
    except RateLow as e:
        log(f"stopped: {e}; the old index stays")
        return 3
    except Exception as e:  # logged for the scheduler's log file; the old index stays
        log(f"failed: {type(e).__name__}: {e}")
        return 1
    finally:
        lock_file.unlink(missing_ok=True)


if __name__ == "__main__":
    sys.exit(main())
