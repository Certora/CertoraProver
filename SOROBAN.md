# Soroban verification

## Linked WASM transactions

Use the [linked verifier](linked/README.md) to check a fixed set of compiled
contracts together. It resolves calls synchronously and rolls back storage,
modeled lifetimes and events at each failed invocation. The standard
single-module Sunbeam runner continues to use request traces and the optional
transfer summary described below.

## Branch results in 8.22.0-soro.4

The prover keeps the selected value when a `br_if` reaches a `block`, `if`
or function result. On the taken path, `br`, `br_if` and `br_table` discard
intermediate operands above the target scope and carry its result. On
fallthrough `br_if` consumes only the condition. A branch to a loop restarts
it with no arguments, even when normal completion produces a result.
Block signatures must be empty or a single inline numeric result. The
standalone controls below check each outcome and refute excluded paths.

## Verification performance in 8.22.0-soro.3

With `-Dcvt.soroban.scalarDefs=true` and `-smt_useBV`, LeinoWP exposes
single-definition Boolean and 256-bit scalar assignments as equations so
Z3 can substitute them before solving branch conditions. The verifier
checks final dynamic single assignment form (`DSAChecker.checkFinalDSA`).
The write must dominate every use. On paths that skip the write, extend
the model by evaluating the total SMT expression in program order.
Division traps, assumptions, assertions and joins retain their path guards.
The pass counts havoc writes and leaves maps and statement-tracking mode
alone. It counts definitions in the current verification program, including
when checking a split. The original assignment and variable remain available
for counterexamples.

Only `expect_error` can set the expected-error register to a non-void value.
When no such write exists after inlining, skip the redundant exit checks.
Run the controls below both normally and with
`JAVA_TOOL_OPTIONS=-Dcvt.soroban.scalarDefs=true`. They include the zero
path of a guarded division and expected-error, wrong-error and trap cases.

## Host model introduced in 8.22.0-soro.2

The [protocol 30 inventory](soroban-coverage.tsv) compares imports with
`soroban-env-common` 30.0.1. Regenerate it with
`python3 scripts/soroban-coverage.py /path/to/env.json > soroban-coverage.tsv`.
The generator checks export names, argument types and return types. It
classifies dispatch conservatively: a partial model implements some behavior,
an unconstrained result can have any value allowed by the return encoding,
and a no-op has no modeled effect. Unsupported imports have no matching ABI.
For example, TTL extension does not advance a ledger or expire a key.

Run `python3 scripts/soroban-controls.py build/libs/emv-0.4-jar-with-dependencies.jar`
with `wasm-tools` and the solvers on `PATH`. The controls require both the
per-rule verdict and process status. A passing negative control must produce
a counterexample, so a timeout cannot count as detection.

* WASM value-producing branches copy their outgoing stack into the join
  registers on each edge. Vector search checks the configured unroll bound
  with an assertion. A match inside the prefix fixes the first index; a miss
  requires reaching the end. A revert would hide the unexplored suffix.
* `obj_cmp` compares signed and unsigned 64/128-bit values across representations.
  Symbols use ASCII order with zero padding, since NUL cannot occur in a
  symbol. Other unequal objects retain an arbitrary comparison sign.
* A vector built by pushes and a constant-length bulk vector share a chain
  of element digests. Maps sum key/value pair digests modulo 2^256. Updating
  or deleting a key subtracts its old contribution. This makes construction
  order irrelevant. Sums need not be injective, so distinct maps can alias
  in the model. Bulk records assume valid sorted unique symbol fields.
  Sparse packing omits Void values; sparse unpacking supplies Void for
  missing fields. Dynamic lengths can yield unconstrained contents.
* Muxed addresses project to a stable symbolic base address and unsigned
  ID. These projections do not establish a particular network encoding.

### Rule imports

The following `env` names have prefix `CERTORA_SOROBAN_`. Counts and
zero-based indices are raw `i64`; field values are Soroban Vals. Out-of-range
trace reads fail verification. Each rule starts with empty traces.

| Functions | Meaning |
| --- | --- |
| `is_auth`, `requested` | Permission and successful request membership respectively. `reset_requests` clears membership only. |
| `auth_count`, `auth_principal`, `auth_scope` | Successful requests in order. Void means the full invocation; a vector contains the scoped arguments, including an empty scope. |
| `event_count`, `event_topics`, `event_data` | Emitted topics and payload in order. |
| `call_count`, `call_target`, `call_function`, `call_args` | External requests; ordinary results are unconstrained. |
| `upgrade_count`, `upgrade_hash` | Requested replacement code hashes. Replacement code does not run. |
| `expect_error` | Require the specified contract error on exit. A different error, ordinary trap or normal return fails the rule. |
| `digest_cmp` | Zero for equal structural digests, one otherwise. For canonical values where only equality matters, this avoids constructing ordering expressions. |

For a straight-line batch of mandatory `transfer(Address, Address, i128)`
calls, fund accounts with `token_fund(asset, owner, amount)` (others start
at zero), execute the caller and invoke `token_step()` once per request.
`token_failed()` and `token_balance(asset, owner)` require the entire trace
to have been consumed. Each transfer debits before crediting; negative
amounts, insufficient funds or overflow abort the batch. Only a successful
batch exposes its working balances. The first failure restores the initial
balances of **all** assets. Optional calls and other signatures fail the
check. This is a transfer summary over a completed request trace. It cannot
model callbacks, decisions based on callee results, authorization trees,
arbitrary linked WASM, or rollback of unrelated contract state. Check those
on the host. The Soro `swap_transfer_journal` control pairs this model
with real asset-contract tests.

## Local Soroban performance tests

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

## Mutation testing

Add `-Dcvt.soroban.smallWitness=true` alongside `-Dcvt.soroban.wholeQuery=true`
to search for counterexamples on a small ledger. On eligible single-Z3
Soroban bit-vector root queries, a second process checks the same formula
with extra constraints. It tries unit amounts, small balances and distinct
participants. An address following the amount often identifies the account
whose balance is being checked, so the search tries the first participant
for that address.

Only SAT from this process can win. An unsatisfiable restricted query is
inconclusive; the unrestricted solver and normal splitting remain available.
This option can increase CPU usage and delay proofs under contention.

To obtain a mutation input from Soro, run
`SORO_KEEP_CERTORA=1 python3 tests/verify_ci.py TokenMutations.test_token_balance_mutations`.
Set `RUN` to the `soro-certora-prove-*` directory under the printed mutant
evidence directory. From this checkout compare the same JAR with both schedules:

```sh
JAR=build/libs/emv-0.4-jar-with-dependencies.jar
python3 scripts/soroban-replay.py "$JAR" "$RUN"
python3 scripts/soroban-replay.py --small-witness "$JAR" "$RUN"
```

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

In a separate comparison with the same rebuilt fork JAR and whole-query
scheduling, the mutation input took 596.00 seconds (241 problems) with the
small-ledger search disabled. With it enabled, two runs took 113.40 and
133.92 seconds (104 and 124 problems). The first enabled run found the
delegated-transfer violation in one problem, versus 103 without the extra
search. All runs matched all 72 mutation outcomes. The unmodified PausableToken
also matched all 72 outcomes with the option enabled in 162.42 seconds.
These runs had varying background load; use the option selectively for
mutation tests.
