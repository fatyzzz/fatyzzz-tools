# Index for fatyzzz Launcher

`build_index.py` builds `index.json` (and `index.json.gz`) with everything fatyzzz Launcher used to ask the GitHub
API for on every start: the source list of arius77R/bitwig-mods-list, the repositories found by the `patchbay-mod`,
`patchbay-devices` and `patchbay-themes` topics, and per repository its card info, releases with assets and its file
tree. It uploads the file to the `index` release of fatyzzz/fatyzzz-tools, where the launcher downloads it from

    https://github.com/fatyzzz/fatyzzz-tools/releases/download/index/index.json

Release downloads don't count against the API limit. The launcher trusts the index for 6 hours, so it should be
rebuilt every hour; it is uploaded only when something changed (and at least every 3 hours so it never looks old).
A run costs about 100-200 API requests of the token's 5000 an hour.

Python 3.9+, standard library only. Works on Windows and Linux.

## Run

    python build_index.py --dry-run      # build into out\ only, no token needed (without one, some repos are left out)
    python build_index.py                # build and upload; needs GH_TOKEN

Token: a fine-grained token with Contents read and write on fatyzzz/fatyzzz-tools only (public repositories are
readable with any token). It is read from `GH_TOKEN`, `GITHUB_TOKEN` or `gh auth token`.

Exit codes: 0 done (uploaded or unchanged), 1 error, 2 no token, 3 API limit running low (old index kept),
4 another run is still going. A lock file `out\build_index.lock` older than 2 hours is taken over.

## Windows (scheduled task)

Copy `build_index.py` and `run-index.cmd` to a folder, e.g. `C:\fatyzzz-index`, and put the token alone on the
first line of `C:\fatyzzz-index\token.txt` (or set `GH_TOKEN` for the user). Try it once:

    C:\fatyzzz-index\run-index.cmd
    type C:\fatyzzz-index\index.log

Then create the hourly task (runs while the user is logged on, catches up after sleep):

    schtasks /Create /TN "fatyzzz index" /TR "C:\fatyzzz-index\run-index.cmd" /SC HOURLY /MO 1 /ST 00:07 /RL LIMITED /F
    powershell -NoProfile -Command "$s = New-ScheduledTaskSettingsSet -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Minutes 30) -MultipleInstances IgnoreNew; Set-ScheduledTask -TaskName 'fatyzzz index' -Settings $s"

`schtasks` has no switch for "start when available", hence the second line. Check it with
`schtasks /Query /TN "fatyzzz index" /V /FO LIST` and run it now with `schtasks /Run /TN "fatyzzz index"`.
The log is `index.log` next to the script, rotated to `index.log.1` above 1 MB.

## Linux

    7 * * * * cd /opt/fatyzzz-index && GH_TOKEN=$(cat token.txt) python3 build_index.py >> index.log 2>&1

## GitHub Actions

`.github/workflows/index.yml` runs the builder right after a release of this repository is published or edited,
and every 15 minutes for everyone else's repositories (GitHub has no event for a release in a repository we don't
own, so they are polled). The file is uploaded only when something changed. It uses the workflow's own token.
Run it by hand with `gh workflow run Index`. GitHub may start scheduled runs late and switches them off after
60 days without a commit, so the hourly task above is still worth keeping as a backup.
