(module $soroban_good_xorswap_contract.wasm
  (type $t0 (func (param i32)))
  (type $t1 (func))
  (type $t2 (func (param i64 i64) (result i64)))
  (import "env" "CERTORA_assert_c" (func $CERTORA_assert_c (type $t0)))
  (func $_ZN29soroban_good_xorswap_contract10CERTORA_assert17h0c4b8a347232dd84E (type $t1)
    i32.const 1
    call $CERTORA_assert_c)
  (func $xorswap (type $t2) (param $p0 i64) (param $p1 i64) (result i64)
    block  ;; label = @1
      local.get $p0
      i64.const 255
      i64.and
      i64.const 4
      i64.ne
      br_if 0 (;@1;)
      local.get $p1
      i64.const 255
      i64.and
      i64.const 4
      i64.ne
      br_if 0 (;@1;)
      local.get $p1
      i64.const -4294967292
      i64.and
      return
    end
    unreachable
    unreachable)
  (func $verify_xorswap (type $t2) (param $p0 i64) (param $p1 i64) (result i64)
    block  ;; label = @1
      local.get $p0
      i64.const 255
      i64.and
      i64.const 4
      i64.ne
      br_if 0 (;@1;)
      local.get $p1
      i64.const 255
      i64.and
      i64.const 4
      i64.ne
      br_if 0 (;@1;)
      call $_ZN29soroban_good_xorswap_contract10CERTORA_assert17h0c4b8a347232dd84E
      i64.const 2
      return
    end
    unreachable
    unreachable)
  (func $_ (type $t1))
  (memory $memory 16)
  (global $__stack_pointer (mut i32) (i32.const 1048576))
  (global $__data_end i32 (i32.const 1048576))
  (global $__heap_base i32 (i32.const 1048576))
  (export "memory" (memory $memory))
  (export "xorswap" (func $xorswap))
  (export "verify_xorswap" (func $verify_xorswap))
  (export "_" (func $_))
  (export "__data_end" (global $__data_end))
  (export "__heap_base" (global $__heap_base)))
