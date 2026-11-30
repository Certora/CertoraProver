(module $structs.wasm
  (type $t0 (func (param i64) (result i64)))
  (type $t1 (func (param i64 i64) (result i64)))
  (type $t2 (func (param i64 i64 i64 i64) (result i64)))
  (type $t3 (func (param i32)))
  (type $t4 (func (param i64) (result i32)))
  (type $t5 (func (param i64)))
  (type $t6 (func))
  (import "i" "_" (func $_ZN17soroban_env_guest5guest3int12obj_from_u6417h788fafa7088af499E (type $t0)))
  (import "l" "0" (func $_ZN17soroban_env_guest5guest6ledger17has_contract_data17haedca93b181f64b5E (type $t1)))
  (import "l" "1" (func $_ZN17soroban_env_guest5guest6ledger17get_contract_data17hfbbbcfcd85da7910E (type $t1)))
  (import "m" "a" (func $_ZN17soroban_env_guest5guest3map27map_unpack_to_linear_memory17h1bc9417c30689c92E (type $t2)))
  (import "i" "0" (func $_ZN17soroban_env_guest5guest3int10obj_to_u6417h1219c106b3eecbbdE (type $t0)))
  (import "env" "CERTORA_assert_c" (func $CERTORA_assert_c (type $t3)))
  (func $_ZN7structs3get17h3a7a8e33004f1376E (type $t4) (param $p0 i64) (result i32)
    (local $l1 i32) (local $l2 i32)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l1
    global.set $__stack_pointer
    block  ;; label = @1
      block  ;; label = @2
        local.get $p0
        i64.const 72057594037927935
        i64.gt_u
        br_if 0 (;@2;)
        local.get $p0
        i64.const 8
        i64.shl
        i64.const 6
        i64.or
        local.set $p0
        br 1 (;@1;)
      end
      local.get $p0
      call $_ZN17soroban_env_guest5guest3int12obj_from_u6417h788fafa7088af499E
      local.set $p0
    end
    i32.const 0
    local.set $l2
    block  ;; label = @1
      local.get $p0
      i64.const 1
      call $_ZN17soroban_env_guest5guest6ledger17has_contract_data17haedca93b181f64b5E
      i64.const 1
      i64.ne
      br_if 0 (;@1;)
      local.get $p0
      i64.const 1
      call $_ZN17soroban_env_guest5guest6ledger17get_contract_data17hfbbbcfcd85da7910E
      local.set $p0
      i32.const 0
      local.set $l2
      block  ;; label = @2
        loop  ;; label = @3
          local.get $l2
          i32.const 16
          i32.eq
          br_if 1 (;@2;)
          local.get $l1
          local.get $l2
          i32.add
          i64.const 2
          i64.store
          local.get $l2
          i32.const 8
          i32.add
          local.set $l2
          br 0 (;@3;)
        end
      end
      block  ;; label = @2
        local.get $p0
        i64.const 255
        i64.and
        i64.const 76
        i64.ne
        br_if 0 (;@2;)
        local.get $p0
        i32.const 1048588
        i64.extend_i32_u
        i64.const 32
        i64.shl
        i64.const 4
        i64.or
        local.get $l1
        i64.extend_i32_u
        i64.const 32
        i64.shl
        i64.const 4
        i64.or
        i64.const 8589934596
        call $_ZN17soroban_env_guest5guest3map27map_unpack_to_linear_memory17h1bc9417c30689c92E
        drop
        block  ;; label = @3
          local.get $l1
          i64.load
          local.tee $p0
          i32.wrap_i64
          i32.const 255
          i32.and
          local.tee $l2
          i32.const 6
          i32.eq
          br_if 0 (;@3;)
          local.get $l2
          i32.const 64
          i32.ne
          br_if 1 (;@2;)
          local.get $p0
          call $_ZN17soroban_env_guest5guest3int10obj_to_u6417h1219c106b3eecbbdE
          drop
        end
        local.get $l1
        i64.load offset=8
        local.tee $p0
        i64.const 255
        i64.and
        i64.const 4
        i64.ne
        br_if 0 (;@2;)
        i32.const 1
        local.get $p0
        i64.const 32
        i64.shr_u
        local.tee $p0
        i64.const 2
        i64.eq
        i32.const 1
        i32.shl
        local.get $p0
        i64.const 1
        i64.eq
        select
        local.tee $l2
        br_if 1 (;@1;)
      end
      unreachable
    end
    local.get $l1
    i32.const 16
    i32.add
    global.set $__stack_pointer
    local.get $l2)
  (func $structs_fail (type $t5) (param $p0 i64)
    (local $l1 i32) (local $l2 i32)
    local.get $p0
    call $_ZN7structs3get17h3a7a8e33004f1376E
    local.set $l1
    local.get $p0
    call $_ZN7structs3get17h3a7a8e33004f1376E
    local.set $l2
    block  ;; label = @1
      block  ;; label = @2
        block  ;; label = @3
          local.get $l1
          i32.const 255
          i32.and
          br_table 2 (;@1;) 0 (;@3;) 1 (;@2;)
        end
        local.get $l2
        i32.const 255
        i32.and
        local.tee $l1
        i32.const 0
        i32.ne
        call $_ZN7certora14CERTORA_assert17hf040153e0f5ed832E
        local.get $l1
        i32.eqz
        br_if 1 (;@1;)
        local.get $l2
        i32.const 255
        i32.and
        i32.const 2
        i32.eq
        call $_ZN7certora14CERTORA_assert17hf040153e0f5ed832E
        return
      end
      call $_ZN4core9panicking9panic_fmt17hdc8d2d914c0710e4E
      unreachable
    end
    call $_ZN4core6option13unwrap_failed17h3ce55dfb858a8bb8E
    unreachable)
  (func $_ZN7certora14CERTORA_assert17hf040153e0f5ed832E (type $t3) (param $p0 i32)
    local.get $p0
    call $CERTORA_assert_c)
  (func $_ZN4core9panicking9panic_fmt17hdc8d2d914c0710e4E (type $t6)
    unreachable)
  (func $_ZN4core6option13unwrap_failed17h3ce55dfb858a8bb8E (type $t6)
    call $_ZN4core9panicking5panic17h277083fe55d571d7E
    unreachable)
  (func $structs_pass (type $t5) (param $p0 i64)
    (local $l1 i32) (local $l2 i32)
    local.get $p0
    call $_ZN7structs3get17h3a7a8e33004f1376E
    local.set $l1
    local.get $p0
    call $_ZN7structs3get17h3a7a8e33004f1376E
    local.set $l2
    block  ;; label = @1
      block  ;; label = @2
        block  ;; label = @3
          local.get $l1
          i32.const 255
          i32.and
          br_table 2 (;@1;) 0 (;@3;) 1 (;@2;)
        end
        local.get $l2
        i32.const 255
        i32.and
        local.tee $l1
        i32.const 0
        i32.ne
        call $_ZN7certora14CERTORA_assert17hf040153e0f5ed832E
        local.get $l1
        i32.eqz
        br_if 1 (;@1;)
        local.get $l2
        i32.const 255
        i32.and
        i32.const 1
        i32.eq
        call $_ZN7certora14CERTORA_assert17hf040153e0f5ed832E
        return
      end
      call $_ZN4core9panicking9panic_fmt17hdc8d2d914c0710e4E
      unreachable
    end
    call $_ZN4core6option13unwrap_failed17h3ce55dfb858a8bb8E
    unreachable)
  (func $_ZN4core9panicking5panic17h277083fe55d571d7E (type $t6)
    call $_ZN4core9panicking9panic_fmt17hdc8d2d914c0710e4E
    unreachable)
  (func $_ (type $t6))
  (memory $memory 17)
  (global $__stack_pointer (mut i32) (i32.const 1048576))
  (global $__data_end i32 (i32.const 1048604))
  (global $__heap_base i32 (i32.const 1048608))
  (export "memory" (memory $memory))
  (export "structs_fail" (func $structs_fail))
  (export "structs_pass" (func $structs_pass))
  (export "_" (func $_))
  (export "__data_end" (global $__data_end))
  (export "__heap_base" (global $__heap_base))
  (data $.rodata (i32.const 1048576) "xfieldyfield\00\00\10\00\06\00\00\00\06\00\10\00\06\00\00\00"))
