(module $soroban_minimal_ghost.wasm
  (type $t0 (func (param i64) (result i64)))
  (type $t1 (func (param i64 i64) (result i64)))
  (type $t2 (func (param i64 i64 i64) (result i64)))
  (type $t3 (func (param i32)))
  (type $t4 (func (result i32)))
  (type $t5 (func))
  (type $t6 (func (param i32 i32) (result i32)))
  (import "v" "3" (func $_ZN17soroban_env_guest5guest3vec7vec_len17haef12a96ec796b25E (type $t0)))
  (import "v" "1" (func $_ZN17soroban_env_guest5guest3vec7vec_get17h34d5d634b0909648E (type $t1)))
  (import "b" "m" (func $_ZN17soroban_env_guest5guest3buf29symbol_index_in_linear_memory17h0a0fa4a8c13db223E (type $t2)))
  (import "env" "CERTORA_assert_c" (func $CERTORA_assert_c (type $t3)))
  (import "env" "CERTORA_nondet_u8_c" (func $CERTORA_nondet_u8_c (type $t4)))
  (func $_ZN72_$LT$soroban_minimal_ghost..SomeEnum$u20$as$u20$nondet..core..Nondet$GT$6nondet17h103bab6500ec496bE (type $t4) (result i32)
    (local $l0 i32)
    block  ;; label = @1
      call $_ZN3cvt13CERTORA_nondet_u817h7e31cba982f804caE
      local.tee $l0
      i32.const 255
      i32.and
      i32.const 3
      i32.lt_u
      br_if 0 (;@1;)
      call $_ZN84_$LT$soroban_minimal_ghost..SomeEnum$u20$as$u20$core..convert..TryFrom$LT$u8$GT$$GT$8try_from19panic_cold_explicit17h148ab558d6901955E
      unreachable
    end
    local.get $l0)
  (func $_ZN3cvt13CERTORA_nondet_u817h7e31cba982f804caE (type $t4) (result i32)
    call $CERTORA_nondet_u8_c)
  (func $_ZN84_$LT$soroban_minimal_ghost..SomeEnum$u20$as$u20$core..convert..TryFrom$LT$u8$GT$$GT$8try_from19panic_cold_explicit17h148ab558d6901955E (type $t5)
    call $_ZN4core9panicking14panic_explicit17h47855c360709a39dE
    unreachable)
  (func $_ZN21soroban_minimal_ghost19init_global_storage17hecaa175c25e45901E (type $t5)
    i32.const 0
    call $_ZN72_$LT$soroban_minimal_ghost..SomeEnum$u20$as$u20$nondet..core..Nondet$GT$6nondet17h103bab6500ec496bE
    i32.store8 offset=1048620)
  (func $entry_pass (type $t3) (param $p0 i32)
    call $_ZN21soroban_minimal_ghost19init_global_storage17hecaa175c25e45901E
    i32.const 0
    call $_ZN72_$LT$soroban_minimal_ghost..SomeEnum$u20$as$u20$nondet..core..Nondet$GT$6nondet17h103bab6500ec496bE
    i32.store8 offset=1048620
    i32.const 1
    call $_ZN3cvt10CERTORA_assert17h408bc6f3f3e27babE)
  (func $_ZN3cvt10CERTORA_assert17h408bc6f3f3e27babE (type $t3) (param $p0 i32)
    local.get $p0
    call $CERTORA_assert_c)
  (func $entry_fail (type $t3) (param $p0 i32)
    (local $l1 i32) (local $l2 i32)
    call $_ZN21soroban_minimal_ghost19init_global_storage17hecaa175c25e45901E
    call $_ZN72_$LT$soroban_minimal_ghost..SomeEnum$u20$as$u20$nondet..core..Nondet$GT$6nondet17h103bab6500ec496bE
    local.set $l1
    i32.const 0
    i32.load8_u offset=1048620
    local.set $l2
    i32.const 0
    local.get $l1
    i32.store8 offset=1048620
    local.get $l2
    local.get $l1
    i32.const 255
    i32.and
    i32.eq
    call $_ZN3cvt10CERTORA_assert17h408bc6f3f3e27babE)
  (func $_ZN4core9panicking14panic_explicit17h47855c360709a39dE (type $t5)
    call $_ZN4core9panicking13panic_display17hbd841ae85eb3dff4E
    unreachable)
  (func $ghost_state_update (type $t0) (param $p0 i64) (result i64)
    (local $l1 i32) (local $l2 i32)
    block  ;; label = @1
      local.get $p0
      i64.const 255
      i64.and
      i64.const 75
      i64.ne
      br_if 0 (;@1;)
      local.get $p0
      call $_ZN17soroban_env_guest5guest3vec7vec_len17haef12a96ec796b25E
      i64.const 32
      i64.shr_u
      i32.wrap_i64
      local.tee $l1
      i32.eqz
      br_if 0 (;@1;)
      block  ;; label = @2
        local.get $p0
        i64.const 4
        call $_ZN17soroban_env_guest5guest3vec7vec_get17h34d5d634b0909648E
        local.tee $p0
        i32.wrap_i64
        i32.const 255
        i32.and
        local.tee $l2
        i32.const 74
        i32.eq
        br_if 0 (;@2;)
        local.get $l2
        i32.const 14
        i32.ne
        br_if 1 (;@1;)
      end
      block  ;; label = @2
        block  ;; label = @3
          block  ;; label = @4
            block  ;; label = @5
              local.get $p0
              i32.const 1048596
              i64.extend_i32_u
              i64.const 32
              i64.shl
              i64.const 4
              i64.or
              i64.const 12884901892
              call $_ZN17soroban_env_guest5guest3buf29symbol_index_in_linear_memory17h0a0fa4a8c13db223E
              i64.const 32
              i64.shr_u
              i32.wrap_i64
              br_table 2 (;@3;) 0 (;@5;) 1 (;@4;) 4 (;@1;)
            end
            i32.const 1
            local.set $l2
            i32.const 1
            local.get $l1
            call $_ZN107_$LT$soroban_sdk..vec..VecTryIter$LT$T$GT$$u20$as$u20$core..iter..traits..exact_size..ExactSizeIterator$GT$3len17hf082de01b50ccdf0E
            br_if 3 (;@1;)
            br 2 (;@2;)
          end
          i32.const 2
          local.set $l2
          i32.const 1
          local.get $l1
          call $_ZN107_$LT$soroban_sdk..vec..VecTryIter$LT$T$GT$$u20$as$u20$core..iter..traits..exact_size..ExactSizeIterator$GT$3len17hf082de01b50ccdf0E
          i32.eqz
          br_if 1 (;@2;)
          br 2 (;@1;)
        end
        i32.const 0
        local.set $l2
        i32.const 1
        local.get $l1
        call $_ZN107_$LT$soroban_sdk..vec..VecTryIter$LT$T$GT$$u20$as$u20$core..iter..traits..exact_size..ExactSizeIterator$GT$3len17hf082de01b50ccdf0E
        br_if 1 (;@1;)
      end
      i32.const 0
      local.get $l2
      i32.store8 offset=1048620
      i64.const 2
      return
    end
    unreachable
    unreachable)
  (func $_ZN107_$LT$soroban_sdk..vec..VecTryIter$LT$T$GT$$u20$as$u20$core..iter..traits..exact_size..ExactSizeIterator$GT$3len17hf082de01b50ccdf0E (type $t6) (param $p0 i32) (param $p1 i32) (result i32)
    block  ;; label = @1
      local.get $p1
      local.get $p0
      i32.lt_u
      br_if 0 (;@1;)
      local.get $p1
      local.get $p0
      i32.sub
      return
    end
    call $_ZN4core9panicking11panic_const24panic_const_sub_overflow17h2aea47e34434dc7fE
    unreachable)
  (func $_ZN4core9panicking9panic_fmt17h5c7ce52813e94bcdE (type $t5)
    unreachable
    unreachable)
  (func $_ZN4core9panicking13panic_display17hbd841ae85eb3dff4E (type $t5)
    call $_ZN4core9panicking9panic_fmt17h5c7ce52813e94bcdE
    unreachable)
  (func $_ZN4core9panicking11panic_const24panic_const_sub_overflow17h2aea47e34434dc7fE (type $t5)
    call $_ZN4core9panicking9panic_fmt17h5c7ce52813e94bcdE
    unreachable)
  (func $_ (type $t5))
  (memory $memory 17)
  (global $__stack_pointer (mut i32) (i32.const 1048576))
  (global $__data_end i32 (i32.const 1048621))
  (global $__heap_base i32 (i32.const 1048624))
  (export "memory" (memory $memory))
  (export "entry_pass" (func $entry_pass))
  (export "entry_fail" (func $entry_fail))
  (export "ghost_state_update" (func $ghost_state_update))
  (export "_" (func $_))
  (export "__data_end" (global $__data_end))
  (export "__heap_base" (global $__heap_base))
  (data $.rodata (i32.const 1048576) "ActiveDeleteStale\00\00\00\00\00\10\00\06\00\00\00\06\00\10\00\06\00\00\00\0c\00\10\00\05\00\00\00"))
