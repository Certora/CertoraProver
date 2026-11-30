(module $soroban_minimal_assume.wasm
  (type $t0 (func (param i32)))
  (type $t1 (func (result i32)))
  (type $t2 (func (param i32 i32)))
  (type $t3 (func (param i32 i32) (result i32)))
  (type $t4 (func))
  (type $t5 (func (param i64 i64) (result i64)))
  (import "env" "CERTORA_assume_c" (func $CERTORA_assume_c (type $t0)))
  (import "env" "CERTORA_assert_c" (func $CERTORA_assert_c (type $t0)))
  (import "env" "CERTORA_nondet_i32_c" (func $CERTORA_nondet_i32_c (type $t1)))
  (func $_ZN22soroban_minimal_assume13spec_entrypt117h47d563ce11140fd0E (type $t2) (param $p0 i32) (param $p1 i32)
    (local $l2 i32)
    local.get $p0
    local.get $p1
    call $_ZN22soroban_minimal_assume16GhostMapContract6simple17hdda53c2dca25a70cE
    local.set $p1
    block  ;; label = @1
      local.get $p0
      i32.const -1
      i32.add
      local.tee $l2
      local.get $p0
      i32.ge_s
      br_if 0 (;@1;)
      local.get $p1
      local.get $l2
      i32.eq
      call $_ZN3cvt10CERTORA_assert17h6ae9dc8a1d16a2e5E
      return
    end
    call $_ZN4core9panicking11panic_const24panic_const_add_overflow17hde776086e9d58b0fE
    unreachable)
  (func $_ZN22soroban_minimal_assume16GhostMapContract6simple17hdda53c2dca25a70cE (type $t3) (param $p0 i32) (param $p1 i32) (result i32)
    local.get $p1
    i32.const -1
    i32.eq
    call $_ZN3cvt10CERTORA_assume17h7e03f394a619fb8cE
    block  ;; label = @1
      local.get $p0
      i32.const 0
      i32.lt_s
      local.get $p1
      local.get $p0
      i32.add
      local.tee $p0
      local.get $p1
      i32.lt_s
      i32.xor
      br_if 0 (;@1;)
      local.get $p0
      return
    end
    call $_ZN4core9panicking11panic_const24panic_const_add_overflow17hde776086e9d58b0fE
    unreachable)
  (func $_ZN3cvt10CERTORA_assert17h6ae9dc8a1d16a2e5E (type $t0) (param $p0 i32)
    local.get $p0
    call $CERTORA_assert_c)
  (func $_ZN4core9panicking11panic_const24panic_const_add_overflow17hde776086e9d58b0fE (type $t4)
    call $_ZN4core9panicking9panic_fmt17h5c7ce52813e94bcdE
    unreachable)
  (func $_ZN22soroban_minimal_assume13spec_entrypt217hfccf7d44dc720e54E (type $t2) (param $p0 i32) (param $p1 i32)
    local.get $p0
    local.get $p1
    call $_ZN22soroban_minimal_assume16GhostMapContract6simple17hdda53c2dca25a70cE
    i32.const -1
    i32.eq
    call $_ZN3cvt10CERTORA_assert17h6ae9dc8a1d16a2e5E)
  (func $entry_pass (type $t4)
    call $_ZN3cvt14CERTORA_nondet_i3217hc62d3ab4a88aad94E
    call $_ZN3cvt14CERTORA_nondet_i3217hc62d3ab4a88aad94E
    call $_ZN22soroban_minimal_assume13spec_entrypt117h47d563ce11140fd0E)
  (func $_ZN3cvt14CERTORA_nondet_i3217hc62d3ab4a88aad94E (type $t1) (result i32)
    call $CERTORA_nondet_i32_c)
  (func $entry_fail (type $t4)
    call $_ZN3cvt14CERTORA_nondet_i3217hc62d3ab4a88aad94E
    call $_ZN3cvt14CERTORA_nondet_i3217hc62d3ab4a88aad94E
    call $_ZN22soroban_minimal_assume13spec_entrypt217hfccf7d44dc720e54E)
  (func $simple (type $t5) (param $p0 i64) (param $p1 i64) (result i64)
    block  ;; label = @1
      local.get $p0
      i64.const 255
      i64.and
      i64.const 5
      i64.ne
      br_if 0 (;@1;)
      local.get $p1
      i64.const 255
      i64.and
      i64.const 5
      i64.ne
      br_if 0 (;@1;)
      local.get $p0
      i64.const 32
      i64.shr_u
      i32.wrap_i64
      local.get $p1
      i64.const 32
      i64.shr_u
      i32.wrap_i64
      call $_ZN22soroban_minimal_assume16GhostMapContract6simple17hdda53c2dca25a70cE
      i64.extend_i32_u
      i64.const 32
      i64.shl
      i64.const 5
      i64.or
      return
    end
    unreachable
    unreachable)
  (func $_ZN3cvt10CERTORA_assume17h7e03f394a619fb8cE (type $t0) (param $p0 i32)
    local.get $p0
    call $CERTORA_assume_c)
  (func $_ZN4core9panicking9panic_fmt17h5c7ce52813e94bcdE (type $t4)
    unreachable
    unreachable)
  (func $_ (type $t4))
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
