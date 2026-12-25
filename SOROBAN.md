# Local Soroban performance tests

This branch targets Certora Prover 8.22.0. Build the standalone JAR with
`./gradlew :shadowJar` using the prerequisites in the README. The output is
`build/libs/emv-0.4-jar-with-dependencies.jar`.

To enable the experimental solver schedule, put
`-Dcvt.soroban.wholeQuery=true` before `-jar`. For splittable Soroban
bit-vector queries with the default solver selection, the prover first tries
one Z3 process at the root and the first two levels of splits. It uses at most
45 seconds per query, subject to the configured solver and global time limits.
This gives Z3 time to finish without repeating work across many splits. Queries with variable
divisors keep the normal schedule because bit-blasting division can be
expensive. The existing split handling and solver portfolio still apply to
deeper subproblems and unsplittable leaves. Explicit BV solver lists and
split timeout flags take precedence.

This schedule can slow down queries that benefit from early splitting or
another solver. Compare outcomes and timings on the intended workload.
Changing solver order may change which valid counterexample is reported.

## Compare with Soro's reference runs

Use Soro's pinned toolchain and `SORO_KEEP_CERTORA=1` to retain the
`soro-certora-prove-*` directories printed by `soro verify`. Keep Java 21,
Z3 4.13.4, cvc5 1.5.0 and rustfilt 0.2.1 on `PATH`. For example, in the
Soro checkout with `SORO_CERTORA_JAR` pointing to the official JAR:

```sh
SORO_KEEP_CERTORA=1 python3 tests/verify_ci.py LockedContracts.test_pausable
```

Set `RUN` to the printed run directory. From the Certora checkout:

```sh
python3 scripts/soroban-replay.py --stock "$SORO_CERTORA_JAR" "$RUN"
python3 scripts/soroban-replay.py build/libs/emv-0.4-jar-with-dependencies.jar "$RUN"
```

`RUN` contains `check.wasm` and one `emv-*/Reports/output.json`. The script
uses the reference report's rule names, Soro's loop bound of four, and the
default 45-second solver timeout. It checks the exit status and every named
rule outcome, including deliberate failures. It does not check witness values,
rerun host tests or produce Soro verification evidence. Soro's checksum gate
continues to require the official JAR.

## Local measurements

These are single runs on a 16-core Ryzen 9 9950X with Java 21. The fork
ran first, then the official release, using identical WASM bytes, rule lists,
solver versions and verification flags. Other prover jobs overlapped part
of the stock run. Wall times depend on contention; CPU seconds include the
JVM and its children. The problem count sums `#splits` across the solving
summaries, including the initial queries.

| Input | Stock → fork wall seconds | Stock → fork CPU seconds | Problems | Matching rules |
| --- | ---: | ---: | ---: | ---: |
| PausableToken | 615.28 → 56.42 | 6063 → 706 | 638 → 101 | 72 |
| SingleOffer | 51.80 → 37.49 | 230 → 258 | 11 → 11 | 8 |
| Swap | 22.29 → 8.59 | 150 → 79 | 8 → 8 | 4 |

The largest difference was `delegated_transfer_balance`: its first
assertion took 197 problems in the stock run and one in the fork. SingleOffer
still spent most of its time on `reach_trade`, which includes variable
division. Its higher CPU cost is a reason to measure both CPU and wall time.

Across all seven locked contracts the Gradle build matched 109 named rule
outcomes. The separate PausableToken mutation run matched Soro's
`expected_mutant_rules()` oracle (51 successes and 21 failures, including
all seven injected failures). It took 1,122 seconds under concurrent prover
load. The corresponding stock mutation run was interrupted, so there is
no paired speedup measurement for that workload.
