(module $soroban_minimal_assume.wasm
  (type $t0 (func (param i64) (result i64)))
  (type $t1 (func (param i32)))
  (type $t2 (func (result i64)))
  (type $t3 (func (param i32 i64)))
  (type $t4 (func (param i64 i64)))
  (type $t5 (func (param i64 i64) (result i64)))
  (type $t6 (func))
  (import "i" "2" (func $_ZN17soroban_env_guest5guest3int10obj_to_i6417hee3eb18ff5d5601dE (type $t0)))
  (import "i" "1" (func $_ZN17soroban_env_guest5guest3int12obj_from_i6417h79eb14b885e7ba16E (type $t0)))
  (import "env" "CERTORA_assume_c" (func $CERTORA_assume_c (type $t1)))
  (import "env" "CERTORA_assert_c" (func $CERTORA_assert_c (type $t1)))
  (import "env" "CERTORA_nondet_i64_c" (func $CERTORA_nondet_i64_c (type $t2)))
  (func $_ZN103_$LT$i64$u20$as$u20$soroban_env_common..convert..TryFromVal$LT$E$C$soroban_env_common..val..Val$GT$$GT$12try_from_val17h7af32372dcc72c63E (type $t3) (param $p0 i32) (param $p1 i64)
    (local $l2 i32) (local $l3 i64)
    block  ;; label = @1
      block  ;; label = @2
        local.get $p1
        i32.wrap_i64
        i32.const 255
        i32.and
        local.tee $l2
        i32.const 65
        i32.eq
        br_if 0 (;@2;)
        block  ;; label = @3
          local.get $l2
          i32.const 7
          i32.eq
          br_if 0 (;@3;)
          i64.const 1
          local.set $l3
          i64.const 34359740419
          local.set $p1
          br 2 (;@1;)
        end
        local.get $p1
        i64.const 8
        i64.shr_s
        local.set $p1
        i64.const 0
        local.set $l3
        br 1 (;@1;)
      end
      i64.const 0
      local.set $l3
      local.get $p1
      call $_ZN17soroban_env_guest5guest3int10obj_to_i6417hee3eb18ff5d5601dE
      local.set $p1
    end
    local.get $p0
    local.get $p1
    i64.store offset=8
    local.get $p0
    local.get $l3
    i64.store)
  (func $_ZN22soroban_minimal_assume13spec_entrypt117hb0b43debc3fcfb6fE (type $t4) (param $p0 i64) (param $p1 i64)
    (local $l2 i64)
    local.get $p0
    local.get $p1
    call $_ZN22soroban_minimal_assume16GhostMapContract6simple17ha2e054751b3f3f38E
    local.set $p1
    block  ;; label = @1
      local.get $p0
      i64.const -1
      i64.add
      local.tee $l2
      local.get $p0
      i64.ge_s
      br_if 0 (;@1;)
      local.get $p1
      local.get $l2
      i64.eq
      call $_ZN3cvt10CERTORA_assert17h6ae9dc8a1d16a2e5E
      return
    end
    call $_ZN4core9panicking11panic_const24panic_const_add_overflow17hde776086e9d58b0fE
    unreachable)
  (func $_ZN22soroban_minimal_assume16GhostMapContract6simple17ha2e054751b3f3f38E (type $t5) (param $p0 i64) (param $p1 i64) (result i64)
    local.get $p1
    i64.const -1
    i64.eq
    call $_ZN3cvt10CERTORA_assume17h7e03f394a619fb8cE
    block  ;; label = @1
      local.get $p0
      i64.const 0
      i64.lt_s
      local.get $p1
      local.get $p0
      i64.add
      local.tee $p0
      local.get $p1
      i64.lt_s
      i32.xor
      br_if 0 (;@1;)
      local.get $p0
      return
    end
    call $_ZN4core9panicking11panic_const24panic_const_add_overflow17hde776086e9d58b0fE
    unreachable)
  (func $_ZN3cvt10CERTORA_assert17h6ae9dc8a1d16a2e5E (type $t1) (param $p0 i32)
    local.get $p0
    call $CERTORA_assert_c)
  (func $_ZN4core9panicking11panic_const24panic_const_add_overflow17hde776086e9d58b0fE (type $t6)
    call $_ZN4core9panicking9panic_fmt17h5c7ce52813e94bcdE
    unreachable)
  (func $_ZN22soroban_minimal_assume13spec_entrypt217h715e3a719687282cE (type $t4) (param $p0 i64) (param $p1 i64)
    local.get $p0
    local.get $p1
    call $_ZN22soroban_minimal_assume16GhostMapContract6simple17ha2e054751b3f3f38E
    i64.const -1
    i64.eq
    call $_ZN3cvt10CERTORA_assert17h6ae9dc8a1d16a2e5E)
  (func $entry_pass (type $t6)
    call $_ZN3cvt14CERTORA_nondet_i6417hc0c6494289ede17aE
    call $_ZN3cvt14CERTORA_nondet_i6417hc0c6494289ede17aE
    call $_ZN22soroban_minimal_assume13spec_entrypt117hb0b43debc3fcfb6fE)
  (func $_ZN3cvt14CERTORA_nondet_i6417hc0c6494289ede17aE (type $t2) (result i64)
    call $CERTORA_nondet_i64_c)
  (func $entry_fail (type $t6)
    call $_ZN3cvt14CERTORA_nondet_i6417hc0c6494289ede17aE
    call $_ZN3cvt14CERTORA_nondet_i6417hc0c6494289ede17aE
    call $_ZN22soroban_minimal_assume13spec_entrypt217h715e3a719687282cE)
  (func $simple (type $t5) (param $p0 i64) (param $p1 i64) (result i64)
    (local $l2 i32)
    global.get $__stack_pointer
    i32.const 32
    i32.sub
    local.tee $l2
    global.set $__stack_pointer
    local.get $l2
    i32.const 16
    i32.add
    local.get $p0
    call $_ZN103_$LT$i64$u20$as$u20$soroban_env_common..convert..TryFromVal$LT$E$C$soroban_env_common..val..Val$GT$$GT$12try_from_val17h7af32372dcc72c63E
    block  ;; label = @1
      local.get $l2
      i32.load offset=16
      br_if 0 (;@1;)
      local.get $l2
      i64.load offset=24
      local.set $p0
      local.get $l2
      local.get $p1
      call $_ZN103_$LT$i64$u20$as$u20$soroban_env_common..convert..TryFromVal$LT$E$C$soroban_env_common..val..Val$GT$$GT$12try_from_val17h7af32372dcc72c63E
      local.get $l2
      i64.load
      i32.wrap_i64
      br_if 0 (;@1;)
      block  ;; label = @2
        block  ;; label = @3
          local.get $p0
          local.get $l2
          i64.load offset=8
          call $_ZN22soroban_minimal_assume16GhostMapContract6simple17ha2e054751b3f3f38E
          local.tee $p0
          i64.const -36028797018963968
          i64.add
          i64.const -72057594037927936
          i64.lt_u
          br_if 0 (;@3;)
          local.get $p0
          i64.const 8
          i64.shl
          i64.const 7
          i64.or
          local.set $p0
          br 1 (;@2;)
        end
        local.get $p0
        call $_ZN17soroban_env_guest5guest3int12obj_from_i6417h79eb14b885e7ba16E
        local.set $p0
      end
      local.get $l2
      i32.const 32
      i32.add
      global.set $__stack_pointer
      local.get $p0
      return
    end
    unreachable
    unreachable)
  (func $_ZN3cvt10CERTORA_assume17h7e03f394a619fb8cE (type $t1) (param $p0 i32)
    local.get $p0
    call $CERTORA_assume_c)
  (func $_ZN4core9panicking9panic_fmt17h5c7ce52813e94bcdE (type $t6)
    unreachable
    unreachable)
  (func $_ (type $t6))
  (memory $memory 16)
  (global $__stack_pointer (mut i32) (i32.const 1048576))
  (global $__data_end i32 (i32.const 1048576))
  (global $__heap_base i32 (i32.const 1048576))
  (export "memory" (memory $memory))
  (export "entry_pass" (func $entry_pass))
  (export "entry_fail" (func $entry_fail))
  (export "simple" (func $simple))
  (export "_" (func $_))
  (export "__data_end" (global $__data_end))
  (export "__heap_base" (global $__heap_base)))
