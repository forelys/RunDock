#!/bin/sh
# Run inside the Linux VM. Only local official Python image, no host mounts or ports.
set -eu
image=python:3.12-alpine
docker version --format 'Docker client {{.Client.Version}}, server {{.Server.Version}}'
docker image inspect "$image" --format 'Image {{.Id}}'

start_workspace() {
    docker run -d --rm --pull=never --network none --read-only \
        --user 65534:65534 --cap-drop ALL --security-opt=no-new-privileges \
        --cpus 0.5 --memory 128m --pids-limit 32 \
        --tmpfs /work:rw,noexec,nosuid,nodev,size=4m,mode=1777 \
        --label dev.serink.rundock.check=environment \
        --entrypoint /bin/sleep "$image" 120
}

cid=
cleanup() {
    if [ -n "$cid" ]; then docker rm -f "$cid" >/dev/null; fi
}
trap cleanup EXIT
trap 'exit 1' INT TERM HUP

cid=$(start_workspace)
docker exec -i "$cid" python -I -B - <<'PY'
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path
import os, sys
print("Python", sys.version.split()[0], "uid", os.getuid())
assert os.getuid() == 65534
assert os.statvfs("/").f_flag & os.ST_RDONLY
assert {p.name for p in Path("/sys/class/net").iterdir()} == {"lo"}
for name, expected in [("cpu.max", "50000 100000"), ("memory.max", "134217728"), ("pids.max", "32")]:
    actual = (Path("/sys/fs/cgroup") / name).read_text().strip()
    print(name, actual)
    assert actual == expected
share = (Decimal("0.10") / 3).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)
Path("/work/first.txt").write_text(str(share * 3))
print("round 1", share * 3)
PY

# A failed test process must not destroy the workspace.
rc=0
docker exec "$cid" python -I -B -c 'import sys; sys.exit(7)' || rc=$?
test "$rc" = 7
echo "observed expected process exit $rc"

docker exec -i "$cid" python -I -B - <<'PY'
from decimal import Decimal
from pathlib import Path
first = Decimal(Path("/work/first.txt").read_text())
assert first == Decimal("0.09")
share = first / 3
last = Decimal("0.10") - share * 2
assert last == Decimal("0.04")
print("round 2", share * 2 + last, "last", last)
PY

# Release the first workspace, then verify that a fresh one has no prior report.
cleanup
cid=
cid=$(start_workspace)
docker exec "$cid" test ! -e /work/first.txt
cleanup
cid=
echo "PASS: limits, exit code, retained report, fresh workspace and cleanup"
