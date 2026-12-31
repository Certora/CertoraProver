(module
  (import "v" "g" (func $vec (param i64 i64) (result i64)))
  (import "d" "0" (func $try (param i64 i64 i64) (result i64)))
  (import "d" "_" (func $call (param i64 i64 i64) (result i64)))
  (import "l" "_" (func $put (param i64 i64 i64) (result i64)))
  (import "l" "1" (func $get (param i64 i64) (result i64)))
  (import "x" "1" (func $emit (param i64 i64) (result i64)))
  (import "x" "5" (func $fail (param i64) (result i64)))
  (import "x" "7" (func $self (result i64)))
  (import "l" "7" (func $ttl (param i64 i64 i64 i64) (result i64)))
  (import "unmodeled" "unknown" (func $unknown (result i64)))
  (import "bad" "abi" (func $bad (result i32)))
  (memory (export "memory") 1)
  (func (export "__foo") (result i64) (i64.const 2))
  (func (export "range") (param i64 i64) (result i64)
    (drop (call $vec (local.get 0) (local.get 1))) (i64.const 2))
  (func $empty (result i64) (call $vec (i64.const 4) (i64.const 4)))
  (func $roundtrip (param i64) (result i64)
    (drop (call $put (call $empty) (local.get 0) (i64.const 1)))
    (call $get (call $empty) (i64.const 1)))
  (func (export "padded") (result i64) (call $roundtrip (i64.const 0x400e)))
  (func (export "canonical") (result i64) (call $roundtrip (i64.const 0x10e)))
  (func $write (result i64)
    (drop (call $emit (call $empty) (i64.const 11)))
    (drop (call $put (call $empty) (i64.const 11) (i64.const 1)))
    (call $ttl (call $empty) (i64.const 1) (i64.const 42949672964) (i64.const 85899345924)))
  (func (export "child") (result i64)
    (drop (call $write)) (call $fail (i64.const 4294967299)))
  (func (export "returned") (result i64)
    (drop (call $write)) (i64.const 4294967299))
  (func (export "trap") (result i64) (drop (call $write)) unreachable)
  (func (export "catch") (param i64 i64) (result i64)
    (drop (call $write))
    (if (i64.ne (call $try (local.get 0) (local.get 1) (call $empty)) (i64.const 4294967299))
      (then unreachable)) (i64.const 2))
  (func (export "abort") (param i64 i64) (result i64)
    (drop (call $write)) (drop (call $call (local.get 0) (local.get 1) (call $empty)))
    (i64.const 2))
  (func (export "fork") (param i64 i64) (result i64)
    (if (i64.eq (local.get 0) (i64.const 4))
      (then (if (i64.eq (local.get 1) (i64.const 4)) (then (return (i64.const 0)))) (return (i64.const 1))))
    (i64.const 2))
  ;; Each variant must return x != 0 ? 2 : y != 0 ? 1 : 0 for tagged u32s.
  (func $bit (export "bit") (param i64) (result i32)
    (if (result i32) (i64.eq (local.get 0) (i64.const 4))
      (then (i32.const 0)) (else (i32.const 1))))
  (func (export "typed") (param i64 i64) (result i64)
    (if (result i64) (i64.eq (local.get 0) (i64.const 4))
      (then (i64.extend_i32_u (call $bit (local.get 1)))) (else (i64.const 2))))
  (func (export "unwind") (param i64 i64) (result i64)
    i64.const -4294967296
    block (result i64)
      i64.const 99
      block
        i64.const 4294967298 local.get 0 i64.const 4 i64.ne br_if 1
        local.get 1 i64.const 4 i64.eq
        if i64.const 4294967296 br 2 end
        i64.const 1 i64.sub br 1
      end
      unreachable
    end
    i64.add)
  (func (export "again") (param i64 i64) (result i64) (local $seen i32)
    loop (result i32)
      local.get 0 i64.const 4 i64.ne
      if (result i32)
        local.get $seen i32.eqz
        if i64.const 99 i32.const 1 local.set $seen br 2 end
        i32.const 2
      else local.get 1 call $bit end
    end i64.extend_i32_u)
  (func (export "table") (param i64 i64) (result i64)
    block (result i32)
      i32.const 99
      block (result i32)
        i32.const 2 local.get 0 i64.const 4 i64.ne br_table 0 1
      end drop drop local.get 1 call $bit
    end i64.extend_i32_u)
  (func (export "exit") (param i64 i64) (result i64)
    i64.const 2 local.get 0 i64.const 4 i64.ne br_if 0
    drop local.get 1 call $bit i64.extend_i32_u)
  (func (export "float") (result i64)
    (drop (block (result f32) (f32.const 0))) (i64.const 2))
  (func (export "params") (result i64)
    i64.const 2 block (param i64) (result i64) end)
  (func (export "multi") (result i64)
    block (result i64 i32) i64.const 2 i32.const 0 end drop)
  (func (export "host") (result i64)
    call $bad i64.extend_i32_u)
  (func (export "handles") (param i64 i64) (result i64)
    (if (i64.ne (local.get 0) (i64.const 77)) (then unreachable))
    (if (i64.ne (local.get 1) (i64.const 8589934669)) (then unreachable))
    (if (i64.eq (call $self) (call $self)) (then unreachable))
    (local.get 1))
  (func (export "forward") (param i64 i64) (result i64)
    (i64.store (i32.const 0) (call $self))
    (i64.store (i32.const 8) (call $self))
    (call $call (local.get 0) (local.get 1) (call $vec (i64.const 4) (i64.const 8589934596))))
  (func (export "invalid") (result i64) (i64.const 4294967373))
  (func (export "badVoid") (result i64) (i64.const 258))
  (func (export "badTag") (result i64) (i64.const 15))
  (func (export "unsupported") (result i64) (call $unknown)))
