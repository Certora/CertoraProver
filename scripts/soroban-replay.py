"""Replay retained Soro 8.22.0 proof inputs outside Soro's pinned verifier."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time


def unique(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("duplicate key in proof report")
    return result


def rules(directory):
    report, = directory.glob("*/Reports/output.json")
    return json.loads(report.read_text(), object_pairs_hook=unique)["rules"]


def summarize(directory):
    stats, = directory.glob("*/Reports/statsdata.json")
    summaries = [
        (entry["split+solve time"]["SMT solving (ms)"], entry["#splits"], key.removesuffix("_solving_summary"))
        for key, entry in json.loads(stats.read_text()).items()
        if key.endswith("_solving_summary")
    ]
    print(f"  {sum(n for _, n, _ in summaries)} solver problems")
    for ms, n, name in sorted(summaries, reverse=True)[:3]:
        print(f"  {ms / 1000:.2f}s SMT, {n} problems: {name}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("runs", type=Path, nargs="+", help="SORO_KEEP_CERTORA=1 run directories")
    parser.add_argument("--timeout", type=int, default=45, help="Soro solver timeout in seconds")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--stock", action="store_true", help="omit the fork's whole-query option")
    mode.add_argument("--small-witness", action="store_true", help="race a small-ledger counterexample search")
    args = parser.parse_args()
    env = os.environ.copy()
    for key in ("NO_PROXY", "no_proxy"):
        env.pop(key, None)
    for run in args.runs:
        expected = rules(run)
        if not expected or set(expected.values()) - {"SUCCESS", "FAIL"}:
            raise SystemExit(f"{run}: incomplete reference results")
        with tempfile.TemporaryDirectory(prefix="soroban-replay-") as tmp:
            wasm = Path(tmp) / "check.wasm"
            wasm.write_bytes((run / "check.wasm").read_bytes())
            java = ["java"] if args.stock else ["java", "-Dcvt.soroban.wholeQuery=true"]
            if args.small_witness:
                java.append("-Dcvt.soroban.smallWitness=true")
            start = time.monotonic()
            proc = subprocess.run([
                *java, "-jar", args.jar.resolve(), wasm, "-smt_useBV", "-multiAssertCheck",
                "-loopIter", "4", "-t", str(args.timeout), "-rule", ",".join(expected),
            ], cwd=tmp, env={**env, "TMPDIR": tmp}, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            elapsed = time.monotonic() - start
            if proc.returncode != (100 if "FAIL" in expected.values() else 0):
                raise SystemExit(proc.stdout.decode(errors="replace"))
            actual = rules(Path(tmp))
            if actual != expected:
                raise SystemExit(f"{run}: differing rules: {expected.items() ^ actual.items()}")
            print(f"{run}: {len(expected)} matching rules in {elapsed:.2f}s", flush=True)
            summarize(Path(tmp))


if __name__ == "__main__":
    main()
