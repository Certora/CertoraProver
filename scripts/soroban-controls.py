"""Exercise Soroban summaries through the standalone prover and real WASM imports."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

JAR = Path(sys.argv[1]).resolve()
IMPORTS = """
(import "env" "CERTORA_assert_c" (func $assert (param i32)))
(import "v" "_" (func $new (result i64)))
(import "v" "6" (func $push (param i64 i64) (result i64)))
(import "v" "d" (func $find (param i64 i64) (result i64)))
(import "i" "6" (func $int (param i64 i64) (result i64)))
(import "x" "0" (func $cmp (param i64 i64) (result i64)))
(import "x" "7" (func $me (result i64)))
(import "x" "1" (func $emit (param i64 i64) (result i64)))
(import "a" "0" (func $full (param i64) (result i64)))
(import "a" "_" (func $scope (param i64 i64) (result i64)))
(import "m" "_" (func $map (result i64)))
(import "m" "0" (func $put (param i64 i64 i64) (result i64)))
(import "m" "2" (func $del (param i64 i64) (result i64)))
(import "v" "g" (func $bulk (param i64 i64) (result i64)))
(import "x" "5" (func $error (param i64) (result i64)))
(import "b" "j" (func $symbol (param i64 i64) (result i64)))
(import "env" "CERTORA_SOROBAN_expect_error" (func $expect (param i64) (result i64)))
(import "d" "_" (func $call (param i64 i64 i64) (result i64)))
(import "env" "CERTORA_SOROBAN_requested" (func $requested (param i64) (result i64)))
(import "a" "4" (func $base (param i64) (result i64)))
(import "a" "5" (func $id (param i64) (result i64)))
(import "m" "b" (func $pack (param i64 i64 i64) (result i64)))
(import "m" "c" (func $unpack (param i64 i64 i64 i64) (result i64)))
(import "m" "3" (func $size (param i64) (result i64)))
(import "m" "9" (func $record (param i64 i64 i64) (result i64)))
(import "m" "a" (func $strict (param i64 i64 i64 i64) (result i64)))
(import "b" "3" (func $bytes (param i64 i64) (result i64)))
(import "l" "6" (func $upgrade (param i64) (result i64)))
"""
for name in ("auth_count", "auth_principal", "auth_scope", "event_count", "event_topics", "event_data",
             "call_count", "call_target", "call_function", "call_args", "upgrade_count", "upgrade_hash"):
    params = "" if name.endswith("count") else "(param i64)"
    IMPORTS += f'(import "env" "CERTORA_SOROBAN_{name}" (func ${name} {params} (result i64)))\n'


def check(bound, cases, helpers=""):
    expected = {k: verdict for k, (verdict, _) in cases.items()}
    functions = ''.join(f'(func (export "{name}") (param $flag i32) {body})\n'
                        for name, (_, body) in cases.items())
    with tempfile.TemporaryDirectory() as tmp:
        wat = Path(tmp) / "check.wat"
        wat.write_text(f"""(module {IMPORTS} (memory (export "memory") 1)
            (data (i32.const 32) "Zyxwvutsrq_abcdefghij")
            (data (i32.const 64) "\\20\\00\\00\\00\\01\\00\\00\\00\\2b\\00\\00\\00\\01\\00\\00\\00")
            (func $choose (param i32) (result i32)
                (if (result i32) (local.get 0) (then (i32.const 3)) (else (i32.const 5))))
            {helpers}
            {functions})""")
        subprocess.run(["wasm-tools", "validate", wat], cwd=tmp, check=True)
        subprocess.run(["wasm-tools", "parse", wat, "-o", "check.wasm"], cwd=tmp, check=True)
        env = {k: v for k, v in os.environ.items() if k.lower() != "no_proxy"}
        proc = subprocess.run(["java", "-jar", JAR, Path(tmp) / "check.wasm", "-smt_useBV",
                               "-multiAssertCheck", "-loopIter", str(bound), "-t", "30",
                               "-rule", ",".join(expected)], cwd=tmp, env=env,
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        reports = list(Path(tmp).glob("*/Reports/output.json"))
        actual = json.loads(reports[0].read_text())["rules"] if len(reports) == 1 else None
        print(f"loopIter={bound}: {actual}", flush=True)
        if actual != expected or proc.returncode != (100 if "FAIL" in expected.values() else 0):
            print(proc.stdout.decode(errors="replace")[-3500:])
            raise SystemExit(f"expected {expected}, exit {proc.returncode}")


# Keep operands below the label, discard temporaries above it only on the
# taken edge, and retain the candidate result on br_if fallthrough.
joins = {
    "block32": ("i32", 15, 13, """
        i32.const 10
        block (result i32)
          i32.const 2 i32.const 3 local.get 0 br_if 0 i32.add
        end i32.add"""),
    "if64": ("i64", 5, 4294967299, """
        i32.const 1 if (result i64)
          i64.const 4294967299 local.get 0 br_if 0 drop i64.const 5
        else unreachable end"""),
    "outer": ("i64", 12, 7, """
        block (result i64)
          i64.const 99
          block (result i32)
            i64.const 7 local.get 0 br_if 1 drop i32.const 1
          end drop drop i64.const 12
        end"""),
    "function": ("i32", 1, 7, """
        i32.const 7 local.get 0 br_if 0 drop local.get 0 i32.eqz"""),
    # Both br_if fallthrough and the empty else go straight to a join.
    "adjacent": ("i32", 11, 14, """
        i32.const 6
        block (result i32) i32.const 5 local.get 0 br_if 0 end
        local.get 0 if i32.const 3 local.set 0 end
        i32.add local.get 0 i32.add"""),
    "loop_result": ("i32", 0, 1, """
        (local $seen i32)
        loop (result i32)
          local.get $seen local.get 0 i32.eqz i32.or i32.eqz
          if i64.const 99 i32.const 1 local.set $seen br 1 end
          local.get $seen
        end"""),
    "table": ("i32", 9, 4, """
        block (result i32)
          i32.const 5
          block (result i32)
            i32.const 4 local.get 0 br_table 0 1
          end i32.add
        end"""),
}
helpers = ""
cases = {}
for name, (ty, zero, nonzero, body) in joins.items():
    helpers += f"(func ${name} (param i32) (result {ty}) {body})\n"
    call = f"(call ${name} (local.get $flag))"
    cases[name] = ("SUCCESS", f"""(local $v {ty}) (local.set $v {call})
        (if (local.get $flag)
          (then (call $assert ({ty}.eq (local.get $v) ({ty}.const {nonzero}))))
          (else (call $assert ({ty}.eq (local.get $v) ({ty}.const {zero})))))""")
    for value in (zero, nonzero):
        cases[f"{name}_exclude_{value}"] = ("FAIL", f"(call $assert ({ty}.ne {call} ({ty}.const {value})))")
# Reduced from the Rust SDK account contract's small-symbol decoder. Each
# failed range check drops its own tentative value before trying the next.
helpers += """(func $offset (param i32) (result i32)
    block (result i32)
      i32.const 46 local.get 0 i32.const 1 i32.sub i32.const 11 i32.lt_u br_if 0
      drop
      i32.const 53 local.get 0 i32.const 12 i32.sub i32.const 26 i32.lt_u br_if 0
      drop
      i32.const 59
    end)"""
cases["range"] = ("SUCCESS", """(local $v i32)
    (local.set $v (call $offset (local.get $flag)))
    (call $assert (i32.eq (local.get $v)
      (if (result i32) (i32.or (i32.eqz (local.get $flag)) (i32.gt_u (local.get $flag) (i32.const 37)))
        (then (i32.const 59))
        (else (if (result i32) (i32.le_u (local.get $flag) (i32.const 11))
          (then (i32.const 46)) (else (i32.const 53)))))))""")
for value in (46, 53, 59):
    cases[f"range_exclude_{value}"] = ("FAIL",
        f"(call $assert (i32.ne (call $offset (local.get $flag)) (i32.const {value})))")
check(2, cases, helpers)

vector = "(call $push (call $push (call $new) (i64.const 4)) (i64.const 4294967300))"
hit = f"(call $find {vector} (i64.const 4294967300))"
search = f"(call $assert (i64.eq {hit} (i64.const 4294967300)))"
wrong = f"(if (local.get $flag) (then (call $assert (i64.eq {hit} (i64.const 2)))))"
minimum = "(call $int (i64.const -9223372036854775808) (i64.const 0))"
maximum = "(call $int (i64.const 9223372036854775807) (i64.const -1))"
check(2, {
    # An arm-local division is defined only on the nonzero path. Lifting
    # its BV equation must leave the zero path available to refute the mutant.
    "guarded_division": ("SUCCESS", """
        (if (local.get $flag) (then
          (call $assert (i32.eq (i32.div_u (local.get $flag) (local.get $flag)) (i32.const 1))))
          (else (call $assert (i32.eqz (local.get $flag)))))"""),
    "zero_path": ("FAIL", """
        (local $x i32)
        (if (local.get $flag) (then
          (local.set $x (i32.div_u (i32.const 15) (local.get $flag))))
          (else (local.set $x (i32.const 16))))
        (call $assert (i32.le_u (local.get $x) (i32.const 15)))"""),
    "join": ("SUCCESS", "(call $assert (i32.lt_u (call $choose (local.get $flag)) (i32.const 6)))"),
    "wrong_arm": ("FAIL", "(call $assert (i32.eq (call $choose (local.get $flag)) (i32.const 3)))"),
    "second": ("SUCCESS", search),
    "wrong": ("FAIL", wrong),
    "ordered": ("SUCCESS", f"""
        (call $assert (i64.eq (call $cmp {minimum} {maximum}) (i64.const -1)))
        (call $assert (i64.eq (call $cmp {maximum} (i64.const -245)) (i64.const 1)))
        (call $assert (i64.eqz (call $cmp (call $int (i64.const -1) (i64.const -1)) (i64.const -245))))"""),
    "reversed": ("FAIL", f"(call $assert (i64.eq (call $cmp {maximum} {minimum}) (i64.const -1)))"),
})
check(1, {"over_bound": ("FAIL", search), "wrong": ("FAIL", wrong)})
check(1, {"prefix": ("SUCCESS", f"(call $assert (i64.eq (call $find {vector} (i64.const 4)) (i64.const 4)))")})
trace = f"""
    (drop (call $full (call $me)))
    (drop (call $scope (call $me) {vector}))
    (drop (call $emit {vector} (i64.const 4)))
    (drop (call $emit (call $new) (i64.const 4294967300)))
"""
one = "(call $put (call $map) (i64.const 4) (i64.const 4))"
two = f"(call $put {one} (i64.const 4294967300) (i64.const 4))"
other = "(call $put (call $map) (i64.const 4294967300) (i64.const 4))"
check(2, {
    "trace": ("SUCCESS", trace + f"""
        (call $assert (i64.eq (call $requested (call $me)) (i64.const 1)))
        (call $assert (i64.eq (call $auth_count) (i64.const 2)))
        (call $assert (i64.eq (call $auth_principal (i64.const 0)) (call $me)))
        (call $assert (i64.eq (call $auth_scope (i64.const 0)) (i64.const 2)))
        (call $assert (i64.eqz (call $cmp (call $auth_scope (i64.const 1)) {vector})))
        (call $assert (i64.eq (call $event_count) (i64.const 2)))
        (call $assert (i64.eqz (call $cmp (call $event_topics (i64.const 0)) {vector})))
        (call $assert (i64.eq (call $event_data (i64.const 1)) (i64.const 4294967300)))"""),
    "wrong_order": ("FAIL", trace + "(call $assert (i64.eq (call $event_data (i64.const 0)) (i64.const 4294967300)))"),
    "missing_auth": ("FAIL", "(call $assert (i64.eq (call $auth_count) (i64.const 1)))"),
    "no_request": ("SUCCESS", "(call $assert (i64.eqz (call $requested (call $me))))"),
    "missing_slot": ("FAIL", "(call $assert (i64.eq (call $auth_scope (i64.const 0)) (i64.const 2)))"),
    "bulk": ("SUCCESS", f"""
        (i64.store (i32.const 0) (i64.const 4))
        (i64.store (i32.const 8) (i64.const 4294967300))
        (call $assert (i64.eqz (call $cmp {vector} (call $bulk (i64.const 4) (i64.const 8589934596)))))"""),
    "maps": ("SUCCESS", f"""
        (call $assert (i64.eqz (call $cmp {two} (call $put {other} (i64.const 4) (i64.const 4)))))
        (call $assert (i64.eqz (call $cmp {one} (call $del {two} (i64.const 4294967300)))))
        (call $assert (i64.eqz (call $cmp {one} (call $put {one} (i64.const 4) (i64.const 4)))))"""),
    "wrong_key": ("FAIL", f"(call $assert (i64.eqz (call $cmp {one} {other})))"),
    "calls": ("SUCCESS", f"""
        (drop (call $call (call $me) (i64.const 14) {vector}))
        (call $assert (i64.eq (call $call_count) (i64.const 1)))
        (call $assert (i64.eq (call $call_target (i64.const 0)) (call $me)))
        (call $assert (i64.eq (call $call_function (i64.const 0)) (i64.const 14)))
        (call $assert (i64.eqz (call $cmp (call $call_args (i64.const 0)) {vector})))"""),
})
expect = "(call $assert (i32.const 1)) (drop (call $expect (i64.const 4294967299)))"
check(2, {
    "named": ("SUCCESS", expect + "(drop (call $error (i64.const 4294967299))) (call $assert (i32.const 0))"),
    "different": ("FAIL", expect + "(drop (call $error (i64.const 3))) (call $assert (i32.const 0))"),
    "trap": ("FAIL", expect + "unreachable"),
    "late_trap": ("FAIL", expect + """
        (drop (call $strict (call $map) (i64.const 274877906948) (i64.const 4) (i64.const 4294967300)))
        (drop (call $error (i64.const 4294967299)))"""),
    "returned": ("FAIL", expect + "(call $assert (i32.const 1))"),
})
z = "(call $symbol (i64.const 137438953476) (i64.const 42949672964))"
underscore = "(call $symbol (i64.const 180388626436) (i64.const 47244640260))"
check(2, {
    "symbols": ("SUCCESS", f"""
        (call $assert (i64.eq (call $cmp {z} {underscore}) (i64.const -1)))
        (call $assert (i64.eq (call $cmp {z} (i64.const 270)) (i64.const -1)))
        (call $assert (i64.eq (call $cmp {underscore} (i64.const 270)) (i64.const 1)))"""),
    "symbols_reversed": ("FAIL", f"(call $assert (i64.eq (call $cmp {z} {underscore}) (i64.const 1)))"),
})
check(2, {
    "upgrade": ("SUCCESS", """
        (local $hash i64)
        (local.set $hash (call $bytes (i64.const 4) (i64.const 137438953476)))
        (drop (call $upgrade (local.get $hash)))
        (call $assert (i64.eq (call $upgrade_count) (i64.const 1)))
        (call $assert (i64.eq (call $upgrade_hash (i64.const 0)) (local.get $hash)))"""),
    "missing_upgrade": ("FAIL", "(call $assert (i64.eq (call $upgrade_count) (i64.const 1)))"),
    "record": ("SUCCESS", """
        (i64.store (i32.const 0) (i64.const 4))
        (i64.store (i32.const 8) (i64.const 4294967300))
        (call $assert (i64.eqz (call $cmp
            (call $record (i64.const 274877906948) (i64.const 4) (i64.const 8589934596))
            (call $put (call $put (call $map) (i64.const 9742) (i64.const 4294967300))
                (i64.const 9486) (i64.const 4)))))"""),
    "sparse": ("SUCCESS", """
        (i64.store (i32.const 0) (i64.const 4))
        (i64.store (i32.const 8) (i64.const 2))
        (call $assert (i64.eq (call $size (call $pack (i64.const 274877906948) (i64.const 4) (i64.const 8589934596))) (i64.const 4294967300)))
        (drop (call $unpack (call $pack (i64.const 274877906948) (i64.const 4) (i64.const 8589934596))
              (i64.const 274877906948) (i64.const 68719476740) (i64.const 8589934596)))
        (call $assert (i64.eq (i64.load (i32.const 16)) (i64.const 4)))
        (call $assert (i64.eq (i64.load (i32.const 24)) (i64.const 2)))"""),
    "mux": ("SUCCESS", """
        (call $assert (i64.eq (call $base (i64.const 78)) (call $base (i64.const 78))))
        (call $assert (i64.eqz (call $cmp (call $id (i64.const 78)) (call $id (i64.const 78)))))"""),
    "mux_reach": ("FAIL", "(drop (call $base (i64.const 78))) (drop (call $id (i64.const 78))) (call $assert (i32.const 0))"),
})
