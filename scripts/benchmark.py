"""VM-only benchmark. The harness supplies sample, mode and plan on stdin."""
import concurrent.futures as futures
import json
import math
import subprocess
import threading
import time
import uuid

tag = "dev.serink.rundock.experiment=" + str(uuid.uuid4())
clock = time.monotonic
limit = threading.BoundedSemaphore(3)
stock = futures.ThreadPoolExecutor(max_workers=1)
lock = threading.Lock()
spare = None
created = []


def elapsed(start):
    return round((clock() - start) * 1000, 1)


def docker(*args, data=None):
    result = subprocess.run(["docker", *args], input=data, capture_output=True,
                            text=True, timeout=20, check=True)
    return result.stdout.strip()


def create():
    if not limit.acquire(timeout=25):
        raise TimeoutError("inventory")
    start = clock()
    cid = docker("run", "-d", "--rm", "--pull=never", "--network", "none", "--read-only",
                 "--user", "65534:65534", "--cap-drop", "ALL", "--security-opt=no-new-privileges",
                 "--cpus", "0.5", "--memory", "128m", "--pids-limit", "32", "--label", tag,
                 "--tmpfs", "/work:rw,noexec,nosuid,nodev,size=4m,mode=1777",
                 "--entrypoint", "/bin/sleep", "python:3.12-alpine", "180")
    duration = elapsed(start)
    start = clock()
    docker("exec", "-i", cid, "python", "-I", "-B", "-c",
           "import sys; open('/work/check.py','w').write(sys.stdin.read())", data=sample)
    init = elapsed(start)
    created.append([duration, init])
    return cid, duration, init


def take():
    global spare
    start = clock()
    if mode == "warm":
        with lock:
            if spare.done():
                cid, _, _ = spare.result()
                spare = stock.submit(create)
                return cid, True, elapsed(start), 0
    cid, duration, init = create()
    return cid, False, duration, init


def drop(cid):
    start = clock()
    docker("rm", "-f", cid)
    limit.release()
    return elapsed(start)


def run(start):
    row = dict(queue=elapsed(start))
    cid, hit, acquire, init = take()
    row.update(cid=cid[:12], hit=hit, acquire=acquire, init=init)
    for i, scenario in enumerate(["ROUND_EACH", "BALANCE_LAST"]):
        before = clock()
        output = docker("exec", cid, "python", "-I", "-B", "/work/check.py", scenario)
        report = json.loads(output)
        row["test" + str(i + 1)] = elapsed(before)
        assert report["actual"] == ("0.09" if i == 0 else "0.10")
        assert report["previousActual"] == ("0.09" if i and mode != "fresh" else None)
        if i == 0:
            row["first"] = elapsed(start)
            if mode == "fresh":
                row["between"] = drop(cid)
                cid, _, duration, init = take()
                row.update(secondCid=cid[:12], acquire2=duration, init2=init)
    row["total"] = elapsed(start)
    row["cleanup"] = drop(cid)
    return row


def summary(rows, field):
    values = sorted(row[field] for row in rows)
    return [values[math.ceil(len(values) * q) - 1] for q in (0.5, 0.95)]


def main():
    global spare
    idle = None
    if mode == "warm":
        spare = stock.submit(create)
        idle = docker("stats", "--no-stream", "--format", "{{.MemUsage}}", spare.result()[0])
    jobs = []
    with futures.ThreadPoolExecutor(max_workers=2) as workers:
        for i in range(plan["count"]):
            jobs.append(workers.submit(run, clock()))
            if plan["interval"] < 0:
                jobs[-1].result()
            if i + 1 < plan["count"]:
                time.sleep(1 if plan["interval"] < 0 else plan["interval"])
    rows = [job.result() for job in jobs]
    if spare is not None:
        drop(spare.result()[0])
    return dict(mode=mode, plan=plan, idle=idle, rows=rows, created=created,
                hits=sum(row["hit"] for row in rows), first=summary(rows, "first"),
                total=summary(rows, "total"), failures=0, timeouts=0)


if __name__ == "__main__":
    try:
        result = main()
    except Exception as error:
        print(type(error).__name__, str(error)[:300])
        raise
    finally:
        stock.shutdown(wait=True)
        remaining = docker("ps", "-aq", "--filter", "label=" + tag).split()
        for cid in remaining:
            docker("rm", "-f", cid)
    result["remaining"] = len(remaining)
    print(json.dumps(result, separators=(",", ":")))
