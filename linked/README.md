# Linked Soroban transactions

This optional verifier executes several compiled WASM modules in one symbolic
transaction. Deploy modules at fixed address Vals, seed a ledger, then invoke
the caller. A `d._` or `d.0` import looks up the actual target, decodes the
small symbol and argument vector, and runs the exported function immediately.
The result goes back on the caller's operand stack. There is no token-specific
transfer logic. A missing deployment or export stops verification.

The verifier is a separate Java 21 companion to `8.22.0-soro.4`. It uses the
prover JAR's Chicory parser and Z3 directly. This keeps the ordinary
single-module TAC pipeline, its unconstrained external returns and its locks
unchanged. Only rules that explicitly deploy the callees get linked semantics.

## Run

Use Temurin 21.0.13.1+2, Z3 4.13.4 and wasm-tools 1.264.0. From the repository root:

```sh
prover=/path/to/certora-prover-8.22.0-soro.4.jar
bash linked/build.sh "$prover" soroban-linked-6.jar
bash linked/controls.sh "$prover" soroban-linked-6.jar
```

The controls execute a parent and child with the same storage key. They check
propagated and caught errors including lifetime and event restoration, a returned
Error Val, a VM trap, relative object references and unsupported imports.
Six branching functions compute the same result with different control flow.
Each must visit exactly three paths and refute a separate false claim on each.
The JAR includes the controls so consumers run the published bytes.
The build checks the base prover digest and records tools, revision and hashes
in the adjacent `.provenance` file. `Controls.java`
shows how to call the API. A rule is trusted Java code: use deterministic
setup and SMT expressions, and make all assumptions before `transact`.
Never take rule source or solver expressions from an untrusted contract.

## What is checked

* `Paths` declares independent 32-bit inputs and zero-extends each to 64 bits.
  The operand stack uses exact 32- and 64-bit bitvectors. For each branch,
  Z3 checks both outcomes. When both are feasible the verifier queues a
  replay with the opposite decision, starting from a fresh solver and ledger.
  Each assertion asks whether its negation is satisfiable on the current
  path. A counterexample includes the input values. Unknown, inconsistent
  assumptions, a path without checks or exhaustion of a bound fails the run.
* `Frame` starts each external invocation with fresh linear memory initialized
  from the deployed module's active data. Internal calls share that memory.
  Each address or vector crossing into the guest gets a fresh even handle.
  Arguments, results and bulk vector elements are translated through that
  frame's table. Unknown, absolute and mistagged references fail verification.
  Host vector reads require an export named `memory` and a valid byte range
  even for empty vectors. The verifier rejects reserved external names
  beginning with `__`, invalid immediate Vals and non-contract errors.
  Small symbols must be concrete and canonical. Protocol 30 drops embedded
  zero groups when serializing a symbol to `ScVal`; rejecting those encodings
  prevents a raw-bit comparison from surviving a lossy storage round trip.
  Internal functions return one `i32` or `i64`. An `if`, `block` or `loop`
  can return either integer type or no value. Taken `br`, `br_if` and
  `br_table` branches discard intermediate operands and carry the result
  to the target. A branch back to a loop supplies no arguments. A `br_if`
  that falls through consumes only its condition. Block parameters and
  multiple results are unsupported. The exact instruction dispatch, including
  direct calls, aligned 64-bit memory accesses and integer arithmetic, is in
  `Frame.java`. Unsupported reached operations stop the proof.
* `Ledger` keys storage by contract, durability and a flat vector of small
  symbols or addresses. Each invocation snapshots all namespaces and the
  event cursor. A contract error or modeled trap restores that snapshot.
  `call` propagates failure; `try_call` can catch a contract error and retain
  previous caller writes. An outer abort undoes earlier successful children.
  Call kind, authorization requests, event attempts and writes (including
  old/new entries, depth and TTL operations) survive rollback as diagnostics.
  Each record identifies its invocation by zero-based index in `attempts()`,
  even when the same principal calls the same method repeatedly. A rule can
  distinguish a late failure from rejection at entry.

## Limits

Contracts use the Soroban `i64` Val ABI. Addresses, dispatch symbols,
pointers and storage keys must have one possible value under the path
conditions. Handles represent a fixed deployment with canonical addresses.
Use valid Vals and check ABI shapes separately. The model assumes authorized
principals from a supplied allowlist; it does not validate credentials,
nested authorization trees or signatures. A single ledger models TTL extension
with a one-unit initial lifetime for new entries and no network cap, expiry,
rent or ledger advancement. It does not model resources, deployment changes,
reentry, catching VM traps or arbitrary Soroban imports.

The limits are 256 paths, 100,000 instructions per ledger, 32 active
invocations, internal call depth 128 and vectors up to 1,024 elements.
Each Z3 query has a ten-second timeout. Limits are verification errors;
they cannot supply a successful proof or a contract failure witness.
