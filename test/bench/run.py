#!/usr/bin/env python3
"""Has the same players walk around on bloodyhell and on Minestom, and writes what that costs each server.

    blood build crowd.main --release -o .cache/crowd
    (cd test/bench/minestom && gradle installDist)
    test/bench/run.py --players 0 100 500 --server-cpus 0-7 --bot-cpus 8-23 --out results.json

The servers get the same cores, and the bots others. Linux only. Java 25 has to be on the PATH.
"""
import argparse, json, os, pathlib, re, signal, socket, statistics, struct, subprocess, sys, tempfile, time

ROOT = pathlib.Path(__file__).resolve().parents[2]
PORT = 25590
VIEW = "-Dminestom.entity-view-distance=8"  # bloodyhell shows players as far as chunks, so Minestom has to as well.


def servers(cpus):
    jars = str(ROOT / "test/bench/minestom/build/install/crowd/lib/*")
    java = ["java", "-Xmx4g", VIEW]
    return {
        "bloodyhell": [str(ROOT / ".cache/crowd")],
        "minestom": java + ["-cp", jars, "bench.Crowd"],
        "minestom-tuned": java + [f"-Dminestom.dispatcher-threads={cpus}", "-Dminestom.new-socket-write-lock=true", "-cp", jars, "bench.Crowd"],
    }


def cores(text):
    return sum(int(b or a) - int(a) + 1 for a, b in (re.fullmatch(r"(\d+)(?:-(\d+))?", p).groups() for p in text.split(",")))


def answers():
    """Whether the server list gets an answer."""
    try:
        with socket.create_connection(("127.0.0.1", PORT), 0.5) as s:
            host = b"localhost"
            hello = b"\x00" + b"\x8b\x06" + bytes([len(host)]) + host + struct.pack(">H", PORT) + b"\x01"
            s.sendall(bytes([len(hello)]) + hello + b"\x01\x00")
            return bool(s.recv(1))
    except OSError:
        return False


def used(pid):
    """Seconds of processor time, over all threads."""
    f = open(f"/proc/{pid}/stat").read().rsplit(")", 1)[1].split()
    return (int(f[11]) + int(f[12])) / os.sysconf("SC_CLK_TCK")


def memory(pid):
    return int(re.search(r"VmRSS:\s+(\d+)", open(f"/proc/{pid}/status").read())[1]) / 1024


def at(sorted_values, q):
    return sorted_values[min(len(sorted_values) - 1, int(len(sorted_values) * q))] if sorted_values else None


def run(name, command, players, a, threads):
    with tempfile.TemporaryDirectory() as tmp:
        log, bot_log = open(f"{tmp}/server", "w+"), open(f"{tmp}/bots", "w+")
        start = time.monotonic()
        server = subprocess.Popen(["taskset", "-c", a.server_cpus] + command, stdout=log, stderr=subprocess.STDOUT)
        bots = None
        try:
            while not answers():
                if server.poll() is not None or time.monotonic() - start > 60:
                    raise RuntimeError("the server didn't start: " + open(log.name).read()[-2000:])
                time.sleep(0.001)
            ready = time.monotonic() - start
            if players:
                jars = str(ROOT / "test/bench/minestom/build/install/crowd/lib/*")
                bots = subprocess.Popen(["taskset", "-c", a.bot_cpus, "java", "-Xmx20g", "-cp", jars, "bench.Bots", str(players), str(threads)], stdout=bot_log, stderr=subprocess.STDOUT)
                while "READY" not in open(bot_log.name).read():
                    if bots.poll() is not None or time.monotonic() - start > 300:
                        raise RuntimeError("not everyone got in: " + open(bot_log.name).read()[-2000:])
                    time.sleep(0.1)
            time.sleep(a.warmup)
            marks = os.path.getsize(log.name), os.path.getsize(bot_log.name)
            cpu, began = used(server.pid), time.monotonic()
            bot_cpu = used(bots.pid) if bots else 0
            time.sleep(a.seconds)
            took = time.monotonic() - began
            cpu, bot_cpu = (used(server.pid) - cpu) / took, ((used(bots.pid) - bot_cpu) / took if bots else 0)
            rss = memory(server.pid)
            if bots and bots.poll() is not None:
                raise RuntimeError("bots left: " + open(bot_log.name).read()[-2000:])
            lines = open(log.name).read()[marks[0]:].splitlines()[1:]
            # Twenty ticks each, and when the last of them was over.
            lines = [l.split() for l in lines if re.fullmatch(r"TICKS( \d+)+ at \d+", l)]
            ticks = sorted(int(t) / 1000 for l in lines for t in l[1:-2])
            tps = (len(lines) - 1) * 20e9 / (int(lines[-1][-1]) - int(lines[0][-1])) if len(lines) > 1 else 0
            seen = [json.loads(l[5:]) for l in open(bot_log.name).read()[marks[1]:].splitlines()[1:] if l.startswith("BOTS {") and l.endswith("}")]
        finally:
            for p in (bots, server):
                if p and p.poll() is None:
                    p.send_signal(signal.SIGKILL)
                    p.wait()
    seconds = sum(s["seconds"] for s in seen)
    delays = sorted(d / 1000 for s in seen for d in s["delays"])
    due = max(0, players - 8) * (players - 1) * 20
    return {
        "server": name, "players": players, "ready_ms": ready * 1000, "rss_mib": rss, "cpu_cores": cpu, "bot_cores": bot_cpu,
        "tps": tps, "tick_ms": {"mean": statistics.fmean(ticks) if ticks else None, "p50": at(ticks, 0.5), "p99": at(ticks, 0.99), "max": at(ticks, 1)},
        "moves_per_s": sum(s["moves"] for s in seen) / seconds if seen else 0, "moves_due_per_s": due,
        "mbit_per_s": sum(s["bytes"] for s in seen) * 8 / 1e6 / seconds if seen else 0,
        "delay_ms": {"p50": at(delays, 0.5), "p99": at(delays, 0.99), "count": len(delays)},
    }


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--players", type=int, nargs="+", default=[0, 100])
    p.add_argument("--servers", nargs="+")
    p.add_argument("--runs", type=int, default=1)
    p.add_argument("--warmup", type=float, default=60)
    p.add_argument("--seconds", type=float, default=30)
    p.add_argument("--server-cpus", required=True)
    p.add_argument("--bot-cpus", required=True)
    p.add_argument("--out", required=True)
    a = p.parse_args()
    all_servers = servers(cores(a.server_cpus))
    results = []
    for n in range(a.runs):
        for players in a.players:
            for name in a.servers or all_servers:
                try:
                    r = run(name, all_servers[name], players, a, max(1, cores(a.bot_cpus) - 2))
                except RuntimeError as e:
                    r = {"server": name, "players": players, "error": str(e)}
                r["run"] = n
                results.append(r)
                print(json.dumps(r), flush=True)
                pathlib.Path(a.out).write_text(json.dumps(results, indent=1))


main()
