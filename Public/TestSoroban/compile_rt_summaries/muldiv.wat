(module $soroban_compilert.wasm
  (type $t0 (func (param i32 i32 i64)))
  (type $t1 (func (param i32)))
  (type $t2 (func (result i64)))
  (type $t3 (func (param i32 i64 i64 i64 i64)))
  (type $t4 (func))
  (type $t5 (func (param i32 i64 i64 i32)))
  (type $t6 (func (param i32 i64 i64 i64 i64 i32)))
  (import "env" "CVT_calltrace_attach_location" (func $CVT_calltrace_attach_location (type $t0)))
  (import "env" "CVT_assert" (func $CVT_assert (type $t1)))
  (import "env" "CVT_nondet_i64" (func $CVT_nondet_i64 (type $t2)))
  (func $mult (type $t3) (param $p0 i32) (param $p1 i64) (param $p2 i64) (param $p3 i64) (param $p4 i64)
    (local $l5 i32)
    global.get $__stack_pointer
    i32.const 48
    i32.sub
    local.tee $l5
    global.set $__stack_pointer
    local.get $l5
    local.get $p2
    i64.const 0
    local.get $p3
    i64.const 0
    call $__multi3
    local.get $l5
    i32.const 16
    i32.add
    local.get $p4
    i64.const 0
    local.get $p1
    i64.const 0
    call $__multi3
    local.get $l5
    i32.const 32
    i32.add
    local.get $p1
    i64.const 0
    local.get $p3
    i64.const 0
    call $__multi3
    block  ;; label = @1
      local.get $p2
      i64.const 0
      i64.ne
      local.get $p4
      i64.const 0
      i64.ne
      i32.and
      local.get $l5
      i64.load offset=8
      i64.const 0
      i64.ne
      i32.or
      local.get $l5
      i64.load offset=24
      i64.const 0
      i64.ne
      i32.or
      local.get $l5
      i32.const 40
      i32.add
      i64.load
      local.tee $p3
      local.get $l5
      i64.load
      local.get $l5
      i64.load offset=16
      i64.add
      i64.add
      local.tee $p2
      local.get $p3
      i64.lt_u
      i32.or
      br_if 0 (;@1;)
      local.get $p0
      local.get $l5
      i64.load offset=32
      i64.store
      local.get $p0
      local.get $p2
      i64.store offset=8
      local.get $l5
      i32.const 48
      i32.add
      global.set $__stack_pointer
      return
    end
    call $_ZN4core9panicking11panic_const23panic_const_div_by_zero17he931327ad9ba09d8E
    unreachable)
  (func $_ZN4core9panicking11panic_const23panic_const_div_by_zero17he931327ad9ba09d8E (type $t4)
    call $_ZN4core9panicking9panic_fmt17hde8b7aa66e2831e1E
    unreachable)
  (func $mult_s (type $t3) (param $p0 i32) (param $p1 i64) (param $p2 i64) (param $p3 i64) (param $p4 i64)
    (local $l5 i32)
    global.get $__stack_pointer
    i32.const 32
    i32.sub
    local.tee $l5
    global.set $__stack_pointer
    local.get $l5
    i32.const 0
    i32.store offset=28
    local.get $l5
    i32.const 8
    i32.add
    local.get $p1
    local.get $p2
    local.get $p3
    local.get $p4
    local.get $l5
    i32.const 28
    i32.add
    call $__muloti4
    block  ;; label = @1
      local.get $l5
      i32.load offset=28
      br_if 0 (;@1;)
      local.get $l5
      i32.const 16
      i32.add
      i64.load
      local.set $p4
      local.get $p0
      local.get $l5
      i64.load offset=8
      i64.store
      local.get $p0
      local.get $p4
      i64.store offset=8
      local.get $l5
      i32.const 32
      i32.add
      global.set $__stack_pointer
      return
    end
    call $_ZN4core9panicking11panic_const23panic_const_div_by_zero17he931327ad9ba09d8E
    unreachable)
  (func $div (type $t3) (param $p0 i32) (param $p1 i64) (param $p2 i64) (param $p3 i64) (param $p4 i64)
    (local $l5 i32)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l5
    global.set $__stack_pointer
    block  ;; label = @1
      local.get $p3
      local.get $p4
      i64.or
      i64.eqz
      br_if 0 (;@1;)
      local.get $l5
      local.get $p1
      local.get $p2
      local.get $p3
      local.get $p4
      call $__udivti3
      local.get $p0
      local.get $l5
      i32.const 8
      i32.add
      i64.load
      i64.store offset=8
      local.get $p0
      local.get $l5
      i64.load
      i64.store
      local.get $l5
      i32.const 16
      i32.add
      global.set $__stack_pointer
      return
    end
    call $_ZN4core9panicking11panic_const23panic_const_div_by_zero17he931327ad9ba09d8E
    unreachable)
  (func $signed_mod (type $t3) (param $p0 i32) (param $p1 i64) (param $p2 i64) (param $p3 i64) (param $p4 i64)
    (local $l5 i32)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l5
    global.set $__stack_pointer
    block  ;; label = @1
      block  ;; label = @2
        local.get $p3
        local.get $p4
        i64.or
        i64.eqz
        br_if 0 (;@2;)
        local.get $p1
        local.get $p2
        i64.const -9223372036854775808
        i64.xor
        i64.or
        i64.const 0
        i64.ne
        br_if 1 (;@1;)
        local.get $p3
        local.get $p4
        i64.and
        i64.const -1
        i64.ne
        br_if 1 (;@1;)
      end
      call $_ZN4core9panicking11panic_const23panic_const_div_by_zero17he931327ad9ba09d8E
      unreachable
    end
    local.get $l5
    local.get $p1
    local.get $p2
    local.get $p3
    local.get $p4
    call $__modti3
    local.get $p0
    local.get $l5
    i32.const 8
    i32.add
    i64.load
    i64.store offset=8
    local.get $p0
    local.get $l5
    i64.load
    i64.store
    local.get $l5
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $signed_div (type $t3) (param $p0 i32) (param $p1 i64) (param $p2 i64) (param $p3 i64) (param $p4 i64)
    (local $l5 i32)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l5
    global.set $__stack_pointer
    block  ;; label = @1
      block  ;; label = @2
        local.get $p3
        local.get $p4
        i64.or
        i64.eqz
        br_if 0 (;@2;)
        local.get $p1
        local.get $p2
        i64.const -9223372036854775808
        i64.xor
        i64.or
        i64.const 0
        i64.ne
        br_if 1 (;@1;)
        local.get $p3
        local.get $p4
        i64.and
        i64.const -1
        i64.ne
        br_if 1 (;@1;)
      end
      call $_ZN4core9panicking11panic_const23panic_const_div_by_zero17he931327ad9ba09d8E
      unreachable
    end
    local.get $l5
    local.get $p1
    local.get $p2
    local.get $p3
    local.get $p4
    call $__divti3
    local.get $p0
    local.get $l5
    i32.const 8
    i32.add
    i64.load
    i64.store offset=8
    local.get $p0
    local.get $l5
    i64.load
    i64.store
    local.get $l5
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_250_mult_120_30000 (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 250
    i64.const 0
    i64.const 120
    i64.const 0
    call $mult
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 42
    call $CVT_calltrace_attach_location
    local.get $l1
    local.get $l2
    i64.const 30000
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_250_mult_120_20000 (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 250
    i64.const 0
    i64.const 120
    i64.const 0
    call $mult
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 49
    call $CVT_calltrace_attach_location
    local.get $l1
    local.get $l2
    i64.const 20000
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_big_mult_ok (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 4294967298
    i64.const 0
    i64.const 4294967299
    i64.const 0
    call $mult
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 56
    call $CVT_calltrace_attach_location
    local.get $l2
    i64.const 21474836486
    i64.xor
    local.get $l1
    i64.const 1
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_big_mult_bad (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 4294967298
    i64.const 0
    i64.const 4294967299
    i64.const 0
    call $mult
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 63
    call $CVT_calltrace_attach_location
    local.get $l1
    local.get $l2
    i64.const 190
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_mult_positive_no_overflow (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const -1
    i64.const 4611686018427387903
    i64.const 2
    i64.const 0
    call $mult_s
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 70
    call $CVT_calltrace_attach_location
    local.get $l2
    i64.const -2
    i64.xor
    local.get $l1
    i64.const 9223372036854775807
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_mult_positive_with_overflow (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 0
    i64.const 4611686018427387904
    i64.const 2
    i64.const 0
    call $mult_s
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 78
    call $CVT_calltrace_attach_location
    local.get $l2
    local.get $l1
    i64.const -9223372036854775808
    i64.xor
    i64.or
    i64.const 0
    i64.ne
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_mult_negative_no_overflow (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 0
    i64.const -4611686018427387904
    i64.const 2
    i64.const 0
    call $mult_s
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 85
    call $CVT_calltrace_attach_location
    local.get $l2
    local.get $l1
    i64.const -9223372036854775808
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_mult_negative_with_overflow (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const -1
    i64.const -4611686018427387905
    i64.const 2
    i64.const 0
    call $mult_s
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 93
    call $CVT_calltrace_attach_location
    local.get $l2
    i64.const -2
    i64.xor
    local.get $l1
    i64.const 9223372036854775807
    i64.xor
    i64.or
    i64.const 0
    i64.ne
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_mult_small_negative (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const -5
    i64.const -1
    i64.const 3
    i64.const 0
    call $mult_s
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 101
    call $CVT_calltrace_attach_location
    local.get $l2
    i64.const -15
    i64.xor
    local.get $l1
    i64.const -1
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_mult_small_negative_wrong (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const -5
    i64.const -1
    i64.const 3
    i64.const 0
    call $mult_s
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 109
    call $CVT_calltrace_attach_location
    local.get $l1
    local.get $l2
    i64.const -15
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_mult_negative_times_positive (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    call $CVT_nondet_i64
    local.set $l1
    call $CVT_nondet_i64
    local.set $l2
    block  ;; label = @1
      local.get $l1
      i64.const -1
      i64.gt_s
      br_if 0 (;@1;)
      local.get $l2
      i64.const 0
      i64.le_s
      br_if 0 (;@1;)
      local.get $l0
      local.get $l1
      local.get $l1
      i64.const 63
      i64.shr_s
      local.get $l2
      i64.const 0
      call $mult_s
      local.get $l0
      i32.const 8
      i32.add
      i64.load
      local.set $l1
      i32.const 1048576
      i32.const 10
      i64.const 118
      call $CVT_calltrace_attach_location
      local.get $l1
      i64.const 63
      i64.shr_u
      i32.wrap_i64
      call $CVT_assert
    end
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_250_div_120_2 (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 250
    i64.const 0
    i64.const 120
    i64.const 0
    call $div
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 126
    call $CVT_calltrace_attach_location
    local.get $l1
    local.get $l2
    i64.const 2
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_250_div_120_1 (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 250
    i64.const 0
    i64.const 120
    i64.const 0
    call $div
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 133
    call $CVT_calltrace_attach_location
    local.get $l1
    local.get $l2
    i64.const 1
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_big_div_ok (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 4294967929897
    i64.const 0
    i64.const 294967929897
    i64.const 0
    call $div
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 140
    call $CVT_calltrace_attach_location
    local.get $l1
    local.get $l2
    i64.const 14
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_big_div_bad (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 4294967929897
    i64.const 0
    i64.const 294967929897
    i64.const 0
    call $div
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 147
    call $CVT_calltrace_attach_location
    local.get $l1
    local.get $l2
    i64.const 1
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_250_signed_div_neg120_neg2 (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 250
    i64.const 0
    i64.const -120
    i64.const -1
    call $signed_div
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 155
    call $CVT_calltrace_attach_location
    local.get $l2
    i64.const -2
    i64.xor
    local.get $l1
    i64.const -1
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_250_signed_div_neg120_1 (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 250
    i64.const 0
    i64.const -120
    i64.const -1
    call $signed_div
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 162
    call $CVT_calltrace_attach_location
    local.get $l1
    local.get $l2
    i64.const 1
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_big_signed_div_ok (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 4294967929897
    i64.const 0
    i64.const -294967929897
    i64.const -1
    call $signed_div
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 169
    call $CVT_calltrace_attach_location
    local.get $l2
    i64.const -14
    i64.xor
    local.get $l1
    i64.const -1
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_big_signed_div_bad (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 4294967929897
    i64.const 0
    i64.const -294967929897
    i64.const -1
    call $signed_div
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 176
    call $CVT_calltrace_attach_location
    local.get $l2
    i64.const -100
    i64.xor
    local.get $l1
    i64.const -1
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_250_signed_mod_neg120_10 (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 250
    i64.const 0
    i64.const -120
    i64.const -1
    call $signed_mod
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 183
    call $CVT_calltrace_attach_location
    local.get $l1
    local.get $l2
    i64.const 10
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_250_signed_mod_neg120_2 (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 250
    i64.const 0
    i64.const -120
    i64.const -1
    call $signed_mod
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 190
    call $CVT_calltrace_attach_location
    local.get $l1
    local.get $l2
    i64.const 2
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_big_signed_mod_ok (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 4294967929897
    i64.const 0
    i64.const -294967929897
    i64.const -1
    call $signed_mod
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 197
    call $CVT_calltrace_attach_location
    local.get $l1
    local.get $l2
    i64.const 165416911339
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $sunbeam_big_signed_mod_bad (type $t4)
    (local $l0 i32) (local $l1 i64) (local $l2 i64)
    global.get $__stack_pointer
    i32.const 16
    i32.sub
    local.tee $l0
    global.set $__stack_pointer
    local.get $l0
    i64.const 4294967929897
    i64.const 0
    i64.const -294967929897
    i64.const -1
    call $signed_mod
    local.get $l0
    i32.const 8
    i32.add
    i64.load
    local.set $l1
    local.get $l0
    i64.load
    local.set $l2
    i32.const 1048576
    i32.const 10
    i64.const 204
    call $CVT_calltrace_attach_location
    local.get $l2
    i64.const -14
    i64.xor
    local.get $l1
    i64.const -1
    i64.xor
    i64.or
    i64.eqz
    call $CVT_assert
    local.get $l0
    i32.const 16
    i32.add
    global.set $__stack_pointer)
  (func $_ZN4core9panicking9panic_fmt17hde8b7aa66e2831e1E (type $t4)
    unreachable
    unreachable)
  (func $_ (type $t4))
  (func $_ZN17compiler_builtins3int19specialized_div_rem12u128_div_rem17h037f7f51afb6bf78E (type $t3) (param $p0 i32) (param $p1 i64) (param $p2 i64) (param $p3 i64) (param $p4 i64)
    (local $l5 i32) (local $l6 i64) (local $l7 i32) (local $l8 i64) (local $l9 i64) (local $l10 i64) (local $l11 i64) (local $l12 i64)
    global.get $__stack_pointer
    i32.const 32
    i32.sub
    local.tee $l5
    global.set $__stack_pointer
    block  ;; label = @1
      block  ;; label = @2
        block  ;; label = @3
          block  ;; label = @4
            block  ;; label = @5
              local.get $p3
              i64.eqz
              br_if 0 (;@5;)
              local.get $p4
              i64.eqz
              br_if 1 (;@4;)
            end
            i64.const 0
            local.set $l6
            local.get $p1
            local.get $p3
            i64.lt_u
            local.get $p2
            local.get $p4
            i64.lt_u
            local.get $p2
            local.get $p4
            i64.eq
            select
            br_if 1 (;@3;)
            local.get $p2
            i64.eqz
            br_if 1 (;@3;)
            local.get $l5
            i32.const 16
            i32.add
            local.get $p3
            local.get $p4
            local.get $p4
            i64.clz
            i32.wrap_i64
            local.get $p2
            i64.clz
            i32.wrap_i64
            i32.sub
            local.tee $l7
            i32.const 127
            i32.and
            call $__ashlti3
            i64.const 1
            local.get $l7
            i32.const 63
            i32.and
            i64.extend_i32_u
            i64.shl
            local.set $l8
            local.get $l5
            i32.const 24
            i32.add
            i64.load
            local.set $l9
            local.get $l5
            i64.load offset=16
            local.set $l10
            i64.const 0
            local.set $l6
            loop  ;; label = @5
              block  ;; label = @6
                local.get $p2
                local.get $l9
                i64.sub
                local.get $p1
                local.get $l10
                i64.lt_u
                i64.extend_i32_u
                i64.sub
                local.tee $l11
                i64.const 0
                i64.lt_s
                br_if 0 (;@6;)
                local.get $l8
                local.get $l6
                i64.or
                local.set $l6
                local.get $p1
                local.get $l10
                i64.sub
                local.tee $p1
                local.get $p3
                i64.lt_u
                local.get $l11
                local.get $p4
                i64.lt_u
                local.get $l11
                local.get $p4
                i64.eq
                select
                br_if 4 (;@2;)
                local.get $l11
                local.set $p2
              end
              local.get $l10
              i64.const 1
              i64.shr_u
              local.get $l9
              i64.const 63
              i64.shl
              i64.or
              local.set $l10
              local.get $l8
              i64.const 1
              i64.shr_u
              local.set $l8
              local.get $l9
              i64.const 1
              i64.shr_u
              local.set $l9
              br 0 (;@5;)
            end
          end
          block  ;; label = @4
            block  ;; label = @5
              local.get $p2
              i64.eqz
              br_if 0 (;@5;)
              block  ;; label = @6
                local.get $p2
                local.get $p3
                i64.lt_u
                br_if 0 (;@6;)
                block  ;; label = @7
                  local.get $p2
                  local.get $p3
                  i64.eq
                  br_if 0 (;@7;)
                  local.get $p2
                  local.get $p2
                  local.get $p3
                  i64.div_u
                  local.tee $l12
                  local.get $p3
                  i64.mul
                  i64.sub
                  local.set $l11
                  block  ;; label = @8
                    local.get $p3
                    i64.const 4294967295
                    i64.gt_u
                    br_if 0 (;@8;)
                    local.get $l11
                    i64.const 32
                    i64.shl
                    local.get $p1
                    i64.const 32
                    i64.shr_u
                    i64.or
                    local.tee $l9
                    local.get $l9
                    local.get $p3
                    i64.div_u
                    local.tee $l9
                    local.get $p3
                    i64.mul
                    i64.sub
                    i64.const 32
                    i64.shl
                    local.get $p1
                    i64.const 4294967295
                    i64.and
                    i64.or
                    local.tee $p1
                    local.get $p1
                    local.get $p3
                    i64.div_u
                    local.tee $l10
                    local.get $p3
                    i64.mul
                    i64.sub
                    local.set $p1
                    local.get $l9
                    i64.const 32
                    i64.shl
                    local.get $l10
                    i64.or
                    local.set $l6
                    local.get $l9
                    i64.const 32
                    i64.shr_u
                    local.get $l12
                    i64.or
                    local.set $l12
                    i64.const 0
                    local.set $l11
                    br 7 (;@1;)
                  end
                  local.get $p1
                  local.get $p3
                  i64.lt_u
                  local.get $l11
                  local.get $p4
                  i64.lt_u
                  local.get $l11
                  local.get $p4
                  i64.eq
                  select
                  br_if 3 (;@4;)
                  local.get $p4
                  i64.const 63
                  i64.shl
                  local.get $p3
                  i64.const 1
                  i64.shr_u
                  i64.or
                  local.set $l9
                  local.get $p3
                  i64.const 63
                  i64.shl
                  local.set $l10
                  i64.const -9223372036854775808
                  local.set $p2
                  i64.const 0
                  local.set $p4
                  block  ;; label = @8
                    loop  ;; label = @9
                      block  ;; label = @10
                        local.get $l11
                        local.get $l9
                        i64.sub
                        local.get $p1
                        local.get $l10
                        i64.lt_u
                        i64.extend_i32_u
                        i64.sub
                        local.tee $l8
                        i64.const 0
                        i64.lt_s
                        br_if 0 (;@10;)
                        local.get $p1
                        local.get $l10
                        i64.sub
                        local.set $p1
                        local.get $p2
                        local.get $p4
                        i64.or
                        local.set $p4
                        local.get $l8
                        i64.eqz
                        br_if 2 (;@8;)
                        local.get $l8
                        local.set $l11
                      end
                      local.get $l10
                      i64.const 1
                      i64.shr_u
                      local.get $l9
                      i64.const 63
                      i64.shl
                      i64.or
                      local.set $l10
                      local.get $p2
                      i64.const 1
                      i64.shr_u
                      local.set $p2
                      local.get $l9
                      i64.const 1
                      i64.shr_u
                      local.set $l9
                      br 0 (;@9;)
                    end
                  end
                  local.get $p1
                  local.get $p3
                  i64.div_u
                  local.tee $l9
                  local.get $p4
                  i64.or
                  local.set $l6
                  local.get $p1
                  local.get $l9
                  local.get $p3
                  i64.mul
                  i64.sub
                  local.set $p1
                  i64.const 0
                  local.set $l11
                  br 6 (;@1;)
                end
                local.get $p1
                local.get $p1
                local.get $p2
                i64.div_u
                local.tee $l6
                local.get $p2
                i64.mul
                i64.sub
                local.set $p1
                i64.const 0
                local.set $l11
                i64.const 1
                local.set $l12
                br 5 (;@1;)
              end
              local.get $l5
              local.get $p3
              local.get $p4
              i32.const 63
              local.get $p3
              i64.clz
              local.tee $l9
              i32.wrap_i64
              local.get $p2
              i64.clz
              local.tee $l10
              i32.wrap_i64
              i32.sub
              i32.const 64
              i32.add
              local.get $l10
              local.get $l9
              i64.eq
              select
              local.tee $l7
              call $__ashlti3
              i64.const 1
              local.get $l7
              i32.const 63
              i32.and
              i64.extend_i32_u
              i64.shl
              local.set $l11
              local.get $l5
              i32.const 8
              i32.add
              i64.load
              local.set $l9
              local.get $l5
              i64.load
              local.set $l10
              i64.const 0
              local.set $p4
              block  ;; label = @6
                loop  ;; label = @7
                  block  ;; label = @8
                    local.get $p2
                    local.get $l9
                    i64.sub
                    local.get $p1
                    local.get $l10
                    i64.lt_u
                    i64.extend_i32_u
                    i64.sub
                    local.tee $l8
                    i64.const 0
                    i64.lt_s
                    br_if 0 (;@8;)
                    local.get $p1
                    local.get $l10
                    i64.sub
                    local.set $p1
                    local.get $l11
                    local.get $p4
                    i64.or
                    local.set $p4
                    local.get $l8
                    i64.eqz
                    br_if 2 (;@6;)
                    local.get $l8
                    local.set $p2
                  end
                  local.get $l10
                  i64.const 1
                  i64.shr_u
                  local.get $l9
                  i64.const 63
                  i64.shl
                  i64.or
                  local.set $l10
                  local.get $l11
                  i64.const 1
                  i64.shr_u
                  local.set $l11
                  local.get $l9
                  i64.const 1
                  i64.shr_u
                  local.set $l9
                  br 0 (;@7;)
                end
              end
              local.get $p1
              local.get $p3
              i64.div_u
              local.tee $l9
              local.get $p4
              i64.or
              local.set $l6
              local.get $p1
              local.get $l9
              local.get $p3
              i64.mul
              i64.sub
              local.set $p1
              i64.const 0
              local.set $l11
              br 3 (;@2;)
            end
            local.get $p1
            local.get $p1
            local.get $p3
            i64.div_u
            local.tee $l6
            local.get $p3
            i64.mul
            i64.sub
            local.set $p1
            i64.const 0
            local.set $l11
            br 2 (;@2;)
          end
          i64.const 0
          local.set $l6
          br 2 (;@1;)
        end
        local.get $p2
        local.set $l11
      end
      i64.const 0
      local.set $l12
    end
    local.get $p0
    local.get $p1
    i64.store offset=16
    local.get $p0
    local.get $l6
    i64.store
    local.get $p0
    i32.const 24
    i32.add
    local.get $l11
    i64.store
    local.get $p0
    local.get $l12
    i64.store offset=8
    local.get $l5
    i32.const 32
    i32.add
    global.set $__stack_pointer)
  (func $__divti3 (type $t3) (param $p0 i32) (param $p1 i64) (param $p2 i64) (param $p3 i64) (param $p4 i64)
    (local $l5 i32) (local $l6 i32)
    global.get $__stack_pointer
    i32.const 32
    i32.sub
    local.tee $l5
    global.set $__stack_pointer
    local.get $l5
    i64.const 0
    local.get $p1
    i64.sub
    local.get $p1
    local.get $p2
    i64.const 0
    i64.lt_s
    local.tee $l6
    select
    i64.const 0
    local.get $p2
    local.get $p1
    i64.const 0
    i64.ne
    i64.extend_i32_u
    i64.add
    i64.sub
    local.get $p2
    local.get $l6
    select
    i64.const 0
    local.get $p3
    i64.sub
    local.get $p3
    local.get $p4
    i64.const 0
    i64.lt_s
    local.tee $l6
    select
    i64.const 0
    local.get $p4
    local.get $p3
    i64.const 0
    i64.ne
    i64.extend_i32_u
    i64.add
    i64.sub
    local.get $p4
    local.get $l6
    select
    call $_ZN17compiler_builtins3int19specialized_div_rem12u128_div_rem17h037f7f51afb6bf78E
    local.get $l5
    i32.const 8
    i32.add
    i64.load
    local.set $p3
    local.get $p0
    i64.const 0
    local.get $l5
    i64.load
    local.tee $p1
    i64.sub
    local.get $p1
    local.get $p4
    local.get $p2
    i64.xor
    i64.const 0
    i64.lt_s
    local.tee $l6
    select
    i64.store
    local.get $p0
    i64.const 0
    local.get $p3
    local.get $p1
    i64.const 0
    i64.ne
    i64.extend_i32_u
    i64.add
    i64.sub
    local.get $p3
    local.get $l6
    select
    i64.store offset=8
    local.get $l5
    i32.const 32
    i32.add
    global.set $__stack_pointer)
  (func $__ashlti3 (type $t5) (param $p0 i32) (param $p1 i64) (param $p2 i64) (param $p3 i32)
    (local $l4 i64)
    block  ;; label = @1
      block  ;; label = @2
        local.get $p3
        i32.const 64
        i32.and
        br_if 0 (;@2;)
        local.get $p3
        i32.eqz
        br_if 1 (;@1;)
        local.get $p2
        local.get $p3
        i32.const 63
        i32.and
        i64.extend_i32_u
        local.tee $l4
        i64.shl
        local.get $p1
        i32.const 0
        local.get $p3
        i32.sub
        i32.const 63
        i32.and
        i64.extend_i32_u
        i64.shr_u
        i64.or
        local.set $p2
        local.get $p1
        local.get $l4
        i64.shl
        local.set $p1
        br 1 (;@1;)
      end
      local.get $p1
      local.get $p3
      i32.const 63
      i32.and
      i64.extend_i32_u
      i64.shl
      local.set $p2
      i64.const 0
      local.set $p1
    end
    local.get $p0
    local.get $p1
    i64.store
    local.get $p0
    local.get $p2
    i64.store offset=8)
  (func $__multi3 (type $t3) (param $p0 i32) (param $p1 i64) (param $p2 i64) (param $p3 i64) (param $p4 i64)
    (local $l5 i64) (local $l6 i64) (local $l7 i64) (local $l8 i64) (local $l9 i64) (local $l10 i64)
    local.get $p0
    local.get $p3
    i64.const 4294967295
    i64.and
    local.tee $l5
    local.get $p1
    i64.const 4294967295
    i64.and
    local.tee $l6
    i64.mul
    local.tee $l7
    local.get $p3
    i64.const 32
    i64.shr_u
    local.tee $l8
    local.get $l6
    i64.mul
    local.tee $l6
    local.get $l5
    local.get $p1
    i64.const 32
    i64.shr_u
    local.tee $l9
    i64.mul
    i64.add
    local.tee $l5
    i64.const 32
    i64.shl
    i64.add
    local.tee $l10
    i64.store
    local.get $p0
    local.get $l8
    local.get $l9
    i64.mul
    local.get $l5
    local.get $l6
    i64.lt_u
    i64.extend_i32_u
    i64.const 32
    i64.shl
    local.get $l5
    i64.const 32
    i64.shr_u
    i64.or
    i64.add
    local.get $l10
    local.get $l7
    i64.lt_u
    i64.extend_i32_u
    i64.add
    local.get $p4
    local.get $p1
    i64.mul
    local.get $p3
    local.get $p2
    i64.mul
    i64.add
    i64.add
    i64.store offset=8)
  (func $__modti3 (type $t3) (param $p0 i32) (param $p1 i64) (param $p2 i64) (param $p3 i64) (param $p4 i64)
    (local $l5 i32) (local $l6 i32)
    global.get $__stack_pointer
    i32.const 64
    i32.sub
    local.tee $l5
    global.set $__stack_pointer
    block  ;; label = @1
      block  ;; label = @2
        local.get $p2
        i64.const -1
        i64.gt_s
        br_if 0 (;@2;)
        local.get $l5
        i64.const 0
        local.get $p1
        i64.sub
        i64.const 0
        local.get $p2
        local.get $p1
        i64.const 0
        i64.ne
        i64.extend_i32_u
        i64.add
        i64.sub
        i64.const 0
        local.get $p3
        i64.sub
        local.get $p3
        local.get $p4
        i64.const 0
        i64.lt_s
        local.tee $l6
        select
        i64.const 0
        local.get $p4
        local.get $p3
        i64.const 0
        i64.ne
        i64.extend_i32_u
        i64.add
        i64.sub
        local.get $p4
        local.get $l6
        select
        call $_ZN17compiler_builtins3int19specialized_div_rem12u128_div_rem17h037f7f51afb6bf78E
        i64.const 0
        local.get $l5
        i64.load offset=16
        local.tee $p3
        i64.sub
        local.set $p4
        i64.const 0
        local.get $l5
        i32.const 24
        i32.add
        i64.load
        local.get $p3
        i64.const 0
        i64.ne
        i64.extend_i32_u
        i64.add
        i64.sub
        local.set $p3
        br 1 (;@1;)
      end
      local.get $l5
      i32.const 32
      i32.add
      local.get $p1
      local.get $p2
      i64.const 0
      local.get $p3
      i64.sub
      local.get $p3
      local.get $p4
      i64.const 0
      i64.lt_s
      local.tee $l6
      select
      i64.const 0
      local.get $p4
      local.get $p3
      i64.const 0
      i64.ne
      i64.extend_i32_u
      i64.add
      i64.sub
      local.get $p4
      local.get $l6
      select
      call $_ZN17compiler_builtins3int19specialized_div_rem12u128_div_rem17h037f7f51afb6bf78E
      local.get $l5
      i32.const 56
      i32.add
      i64.load
      local.set $p3
      local.get $l5
      i64.load offset=48
      local.set $p4
    end
    local.get $p0
    local.get $p4
    i64.store
    local.get $p0
    local.get $p3
    i64.store offset=8
    local.get $l5
    i32.const 64
    i32.add
    global.set $__stack_pointer)
  (func $__muloti4 (type $t6) (param $p0 i32) (param $p1 i64) (param $p2 i64) (param $p3 i64) (param $p4 i64) (param $p5 i32)
    (local $l6 i32) (local $l7 i64) (local $l8 i64) (local $l9 i32) (local $l10 i32)
    global.get $__stack_pointer
    i32.const 96
    i32.sub
    local.tee $l6
    global.set $__stack_pointer
    i64.const 0
    local.set $l7
    i64.const 0
    local.set $l8
    i32.const 0
    local.set $l9
    block  ;; label = @1
      local.get $p1
      local.get $p2
      i64.or
      i64.eqz
      br_if 0 (;@1;)
      local.get $p3
      local.get $p4
      i64.or
      i64.eqz
      br_if 0 (;@1;)
      i64.const 0
      local.get $p3
      i64.sub
      local.get $p3
      local.get $p4
      i64.const 0
      i64.lt_s
      local.tee $l9
      select
      local.set $l7
      i64.const 0
      local.get $p1
      i64.sub
      local.get $p1
      local.get $p2
      i64.const 0
      i64.lt_s
      local.tee $l10
      select
      local.set $l8
      i64.const 0
      local.get $p4
      local.get $p3
      i64.const 0
      i64.ne
      i64.extend_i32_u
      i64.add
      i64.sub
      local.get $p4
      local.get $l9
      select
      local.set $p3
      local.get $p4
      local.get $p2
      i64.xor
      local.set $p4
      block  ;; label = @2
        block  ;; label = @3
          i64.const 0
          local.get $p2
          local.get $p1
          i64.const 0
          i64.ne
          i64.extend_i32_u
          i64.add
          i64.sub
          local.get $p2
          local.get $l10
          select
          local.tee $p2
          i64.eqz
          br_if 0 (;@3;)
          block  ;; label = @4
            local.get $p3
            i64.eqz
            br_if 0 (;@4;)
            local.get $l6
            i32.const 80
            i32.add
            local.get $l7
            local.get $p3
            local.get $l8
            local.get $p2
            call $__multi3
            local.get $l6
            i32.const 88
            i32.add
            i64.load
            local.set $p1
            i32.const 1
            local.set $l9
            local.get $l6
            i64.load offset=80
            local.set $p2
            br 2 (;@2;)
          end
          local.get $l6
          i32.const 64
          i32.add
          local.get $l8
          i64.const 0
          local.get $l7
          local.get $p3
          call $__multi3
          local.get $l6
          i32.const 48
          i32.add
          local.get $p2
          i64.const 0
          local.get $l7
          local.get $p3
          call $__multi3
          local.get $l6
          i32.const 64
          i32.add
          i32.const 8
          i32.add
          i64.load
          local.tee $p2
          local.get $l6
          i64.load offset=48
          i64.add
          local.tee $p1
          local.get $p2
          i64.lt_u
          local.get $l6
          i32.const 48
          i32.add
          i32.const 8
          i32.add
          i64.load
          i64.const 0
          i64.ne
          i32.or
          local.set $l9
          local.get $l6
          i64.load offset=64
          local.set $p2
          br 1 (;@2;)
        end
        block  ;; label = @3
          local.get $p3
          i64.eqz
          br_if 0 (;@3;)
          local.get $l6
          i32.const 32
          i32.add
          local.get $l7
          i64.const 0
          local.get $l8
          local.get $p2
          call $__multi3
          local.get $l6
          i32.const 16
          i32.add
          local.get $p3
          i64.const 0
          local.get $l8
          local.get $p2
          call $__multi3
          local.get $l6
          i32.const 32
          i32.add
          i32.const 8
          i32.add
          i64.load
          local.tee $p2
          local.get $l6
          i64.load offset=16
          i64.add
          local.tee $p1
          local.get $p2
          i64.lt_u
          local.get $l6
          i32.const 16
          i32.add
          i32.const 8
          i32.add
          i64.load
          i64.const 0
          i64.ne
          i32.or
          local.set $l9
          local.get $l6
          i64.load offset=32
          local.set $p2
          br 1 (;@2;)
        end
        local.get $l6
        local.get $l7
        local.get $p3
        local.get $l8
        local.get $p2
        call $__multi3
        local.get $l6
        i32.const 8
        i32.add
        i64.load
        local.set $p1
        i32.const 0
        local.set $l9
        local.get $l6
        i64.load
        local.set $p2
      end
      i64.const 0
      local.get $p2
      i64.sub
      local.get $p2
      local.get $p4
      i64.const 0
      i64.lt_s
      local.tee $l10
      select
      local.set $l8
      i64.const 0
      local.get $p1
      local.get $p2
      i64.const 0
      i64.ne
      i64.extend_i32_u
      i64.add
      i64.sub
      local.get $p1
      local.get $l10
      select
      local.tee $l7
      local.get $p4
      i64.xor
      i64.const 0
      i64.lt_s
      local.get $l9
      i32.or
      local.set $l9
    end
    local.get $p5
    local.get $l9
    i32.store
    local.get $p0
    local.get $l7
    i64.store offset=8
    local.get $p0
    local.get $l8
    i64.store
    local.get $l6
    i32.const 96
    i32.add
    global.set $__stack_pointer)
  (func $__udivti3 (type $t3) (param $p0 i32) (param $p1 i64) (param $p2 i64) (param $p3 i64) (param $p4 i64)
    (local $l5 i32)
    global.get $__stack_pointer
    i32.const 32
    i32.sub
    local.tee $l5
    global.set $__stack_pointer
    local.get $l5
    local.get $p1
    local.get $p2
    local.get $p3
    local.get $p4
    call $_ZN17compiler_builtins3int19specialized_div_rem12u128_div_rem17h037f7f51afb6bf78E
    local.get $l5
    i64.load
    local.set $p4
    local.get $p0
    local.get $l5
    i32.const 8
    i32.add
    i64.load
    i64.store offset=8
    local.get $p0
    local.get $p4
    i64.store
    local.get $l5
    i32.const 32
    i32.add
    global.set $__stack_pointer)
  (memory $memory 17)
  (global $__stack_pointer (mut i32) (i32.const 1048576))
  (global $__data_end i32 (i32.const 1048586))
  (global $__heap_base i32 (i32.const 1048592))
  (export "memory" (memory $memory))
  (export "mult" (func $mult))
  (export "mult_s" (func $mult_s))
  (export "div" (func $div))
  (export "signed_mod" (func $signed_mod))
  (export "signed_div" (func $signed_div))
  (export "sunbeam_250_mult_120_30000" (func $sunbeam_250_mult_120_30000))
  (export "sunbeam_250_mult_120_20000" (func $sunbeam_250_mult_120_20000))
  (export "sunbeam_big_mult_ok" (func $sunbeam_big_mult_ok))
  (export "sunbeam_big_mult_bad" (func $sunbeam_big_mult_bad))
  (export "sunbeam_mult_positive_no_overflow" (func $sunbeam_mult_positive_no_overflow))
  (export "sunbeam_mult_positive_with_overflow" (func $sunbeam_mult_positive_with_overflow))
  (export "sunbeam_mult_negative_no_overflow" (func $sunbeam_mult_negative_no_overflow))
  (export "sunbeam_mult_negative_with_overflow" (func $sunbeam_mult_negative_with_overflow))
  (export "sunbeam_mult_small_negative" (func $sunbeam_mult_small_negative))
  (export "sunbeam_mult_small_negative_wrong" (func $sunbeam_mult_small_negative_wrong))
  (export "sunbeam_mult_negative_times_positive" (func $sunbeam_mult_negative_times_positive))
  (export "sunbeam_250_div_120_2" (func $sunbeam_250_div_120_2))
  (export "sunbeam_250_div_120_1" (func $sunbeam_250_div_120_1))
  (export "sunbeam_big_div_ok" (func $sunbeam_big_div_ok))
  (export "sunbeam_big_div_bad" (func $sunbeam_big_div_bad))
  (export "sunbeam_250_signed_div_neg120_neg2" (func $sunbeam_250_signed_div_neg120_neg2))
  (export "sunbeam_250_signed_div_neg120_1" (func $sunbeam_250_signed_div_neg120_1))
  (export "sunbeam_big_signed_div_ok" (func $sunbeam_big_signed_div_ok))
  (export "sunbeam_big_signed_div_bad" (func $sunbeam_big_signed_div_bad))
  (export "sunbeam_250_signed_mod_neg120_10" (func $sunbeam_250_signed_mod_neg120_10))
  (export "sunbeam_250_signed_mod_neg120_2" (func $sunbeam_250_signed_mod_neg120_2))
  (export "sunbeam_big_signed_mod_ok" (func $sunbeam_big_signed_mod_ok))
  (export "sunbeam_big_signed_mod_bad" (func $sunbeam_big_signed_mod_bad))
  (export "_" (func $_))
  (export "__data_end" (global $__data_end))
  (export "__heap_base" (global $__heap_base))
  (data $.rodata (i32.const 1048576) "src/lib.rs"))
