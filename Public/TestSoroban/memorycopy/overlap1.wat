(module $overlap.wasm
  (type $t0 (func (param i32)))
  (import "env" "CERTORA_assert_c" (func $CERTORA_assert_c (type $t0)))

  (func $main (param $src i32)
    ;; Write the pattern: 0xAA,0xBB,0xCC,0xDD starting at 0
    i32.const 0
    i32.const 0xAA
    i32.store8

    i32.const 1
    i32.const 0xBB
    i32.store8

    i32.const 2
    i32.const 0xCC
    i32.store8

    i32.const 3
    i32.const 0xDD
    i32.store8

    ;; Call memory.copy with overlapping ranges:
    ;; dst = 1, src = 0, len = 3
    i32.const 1
    i32.const 0
    i32.const 3
    memory.copy

    ;; Now memory is:
    ;; [0]   = 0xAA (no change, first byte)
    ;; [1] = 0xAA (copied from src)
    ;; [2] = 0xBB
    ;; [3] = 0xCC

    ;; Check byte 0 == 0xAA
    i32.const 0
    i32.load8_u
    i32.const 0xAA
    i32.eq
    call $CERTORA_assert_c

    ;; Check byte 1 == 0xAA
    i32.const 1
    i32.load8_u
    i32.const 0xAA
    i32.eq
    call $CERTORA_assert_c

    ;; Check byte 2 == 0xBB
    i32.const 2
    i32.load8_u
    i32.const 0xBB
    i32.eq
    call $CERTORA_assert_c

    ;; Check byte 3 == 0xCC
    i32.const 3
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
