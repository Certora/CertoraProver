(module $nooverlap2.wasm
  (type $t0 (func (param i32)))
  (import "env" "CERTORA_assert_c" (func $CERTORA_assert_c (type $t0)))
  (func $main (param $src i32)
    ;; Write a value: 0xAA, 0xBB, 0xCC, 0xDD at src
    local.get $src
    i32.const 0xAA
    i32.store8

    local.get $src
    i32.const 1
    i32.add
    i32.const 0xBB
    i32.store8

    local.get $src
    i32.const 2
    i32.add
    i32.const 0xCC
    i32.store8

    local.get $src
    i32.const 3
    i32.add
    i32.const 0xDD
    i32.store8

    ;; Call memory.copy with non-overlapping ranges:
    ;; dst = src + 8, src = src, len = 3
    local.get $src
    i32.const 8
    i32.add ;; dst = src + 8
    local.get $src
    i32.const 3
    memory.copy

    ;; Check byte at src+8 == 0xAA
    local.get $src
    i32.const 8
    i32.add
    i32.load8_u
    i32.const 0xAA
    i32.eq
    call $CERTORA_assert_c

    ;; Check byte at src+9 == 0xBB
    local.get $src
    i32.const 9
    i32.add
    i32.load8_u
    i32.const 0xBB
    i32.eq
    call $CERTORA_assert_c

    ;; Check byte at src+10 == 0xCC
    local.get $src
    i32.const 10
    i32.add
    i32.load8_u
    i32.const 0xCC
    i32.eq
    call $CERTORA_assert_c
    )
  (memory $mem 1)
  (export "memory" (memory $mem))
  (export "main" (func $main))
  (global $__stack_pointer (mut i32) (i32.const 1048576))
  (global $__data_end i32 (i32.const 1048576))
  (global $__heap_base i32 (i32.const 1048576))
  (export "__data_end" (global $__data_end))
  (export "__heap_base" (global $__heap_base))
)
