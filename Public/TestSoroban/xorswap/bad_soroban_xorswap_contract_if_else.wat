(module $soroban_bad_xorswap_contract.wasm
  (type $t0 (func (param i32)))
  (type $t1 (func (param i64 i64) (result i64)))
  (type $t2 (func))
  (import "env" "CERTORA_assert_c" (func $CERTORA_assert_c (type $t0)))
  (func $_ZN28soroban_bad_xorswap_contract10CERTORA_assert17h8adf5edb3f2dee1bE (type $t0) (param $p0 i32)
    local.get $p0
    call $CERTORA_assert_c)
  (func $xorswap (type $t1) (param $p0 i64) (param $p1 i64) (result i64)
    block  ;; label = @1
      local.get $p0
      i64.const 255
      i64.and
      i64.const 4
      i64.eq
      if ;; label = @91
          local.get $p1
          i64.const 255
          i64.and
          i64.const 4
          i64.ne
          if ;; label = @92
              unreachable
          else
              local.get $p1
              local.get $p0
              i64.xor
              i64.const -4294967296
              i64.and
              i64.const 4
              i64.or
              return
          end
      end
    end
    unreachable
    unreachable)
  (func $verify_xorswap (type $t1) (param $p0 i64) (param $p1 i64) (result i64)
    block  ;; label = @1
      local.get $p0
      i64.const 255
      i64.and
      i64.const 4
      i64.eq
      if ;; label = @90
        local.get $p1
        i64.const 255
        i64.and
        i64.const 4
        i64.eq
        if ;; label = @93
            local.get $p0
            i64.const 4294967296
            i64.lt_u
            call $_ZN28soroban_bad_xorswap_contract10CERTORA_assert17h8adf5edb3f2dee1bE
            i64.const 2
            return
        end
        unreachable
      else
        unreachable
      end
    end
    unreachable
    unreachable)
  (func $_ (type $t2))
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
