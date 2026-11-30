(module $memcpy.wasm
  (type $t0 (func (param i32)))
  (type $t1 (func (param i32 i32)))
  (type $t2 (func (param i32 i32 i32) (result i32)))
  (import "env" "CERTORA_assert_c" (func $CERTORA_assert_c (type $t0)))
  (func $main (type $t0) (param $p0 i32)
    (local $l1 i32) (local $l2 i64) (local $l3 i64) (local $l4 i32) (local $l5 i32) (local $l6 i64) (local $l7 i32) (local $l8 i64) (local $l9 i64)
    global.get $__stack_pointer
    i32.const 96
    i32.sub
    local.tee $l1
    global.set $__stack_pointer
    local.get $l1
    local.get $p0
    i64.load
    local.tee $l2
    i64.store
    local.get $l1
    local.get $p0
    i64.load offset=16
    local.tee $l3
    i64.store offset=16
    local.get $l1
    local.get $p0
    i32.load8_u offset=45
    local.tee $l4
    i32.store8 offset=45
    local.get $l1
    local.get $p0
    i32.load8_u offset=44
    local.tee $l5
    i32.store8 offset=44
    local.get $l1
    local.get $p0
    i64.load offset=32
    local.tee $l6
    i64.store offset=32
    local.get $l1
    local.get $p0
    i32.load offset=40
    local.tee $l7
    i32.store offset=40
    local.get $l1
    local.get $p0
    i32.const 8
    i32.add
    i64.load
    local.tee $l8
    i64.store offset=8
    local.get $l1
    local.get $p0
    i32.const 24
    i32.add
    i64.load
    local.tee $l9
    i64.store offset=24
    local.get $l1
    i32.const 48
    i32.add
    local.get $l1
    call $_ZN6memcpy8return_t17h357fb937279abee8E
    local.get $l2
    local.get $l1
    i64.load offset=48
    i64.xor
    local.get $l8
    local.get $l1
    i32.const 48
    i32.add
    i32.const 8
    i32.add
    i64.load
    i64.xor
    i64.or
    i64.eqz
    call $CERTORA_assert_c
    local.get $l6
    local.get $l1
    i64.load offset=80
    i64.eq
    call $CERTORA_assert_c
    local.get $l5
    local.get $l1
    i32.load8_u offset=92
    i32.eq
    call $CERTORA_assert_c
    local.get $l4
    local.get $l1
    i32.load8_u offset=93
    i32.eq
    call $CERTORA_assert_c
    local.get $l3
    local.get $l1
    i64.load offset=64
    i64.xor
    local.get $l9
    local.get $l1
    i32.const 48
    i32.add
    i32.const 24
    i32.add
    i64.load
    i64.xor
    i64.or
    i64.eqz
    call $CERTORA_assert_c
    local.get $l7
    local.get $l1
    i32.load offset=88
    i32.eq
    call $CERTORA_assert_c
    local.get $l1
    i32.const 96
    i32.add
    global.set $__stack_pointer)
  (func $_ZN6memcpy8return_t17h357fb937279abee8E (type $t1) (param $p0 i32) (param $p1 i32)
    local.get $p0
    local.get $p1
    i32.const 48
    call $memcpy
    drop)
  (func $memcpy (type $t2) (param $p0 i32) (param $p1 i32) (param $p2 i32) (result i32)
    (local $l3 i32) (local $l4 i32) (local $l5 i32) (local $l6 i32) (local $l7 i32) (local $l8 i32) (local $l9 i32) (local $l10 i32)
    block  ;; label = @1
      block  ;; label = @2
        local.get $p2
        i32.const 16
        i32.ge_u
        br_if 0 (;@2;)
        local.get $p0
        local.set $l3
        br 1 (;@1;)
      end
      local.get $p0
      i32.const 0
      local.get $p0
      i32.sub
      i32.const 3
      i32.and
      local.tee $l4
      i32.add
      local.set $l5
      block  ;; label = @2
        local.get $l4
        i32.eqz
        br_if 0 (;@2;)
        local.get $p0
        local.set $l3
        local.get $p1
        local.set $l6
        loop  ;; label = @3
          local.get $l3
          local.get $l6
          i32.load8_u
          i32.store8
          local.get $l6
          i32.const 1
          i32.add
          local.set $l6
          local.get $l3
          i32.const 1
          i32.add
          local.tee $l3
          local.get $l5
          i32.lt_u
          br_if 0 (;@3;)
        end
      end
      local.get $l5
      local.get $p2
      local.get $l4
      i32.sub
      local.tee $l7
      i32.const -4
      i32.and
      local.tee $l8
      i32.add
      local.set $l3
      block  ;; label = @2
        block  ;; label = @3
          local.get $p1
          local.get $l4
          i32.add
          local.tee $l9
          i32.const 3
          i32.and
          i32.eqz
          br_if 0 (;@3;)
          local.get $l8
          i32.const 1
          i32.lt_s
          br_if 1 (;@2;)
          local.get $l9
          i32.const 3
          i32.shl
          local.tee $l6
          i32.const 24
          i32.and
          local.set $p2
          local.get $l9
          i32.const -4
          i32.and
          local.tee $l10
          i32.const 4
          i32.add
          local.set $p1
          i32.const 0
          local.get $l6
          i32.sub
          i32.const 24
          i32.and
          local.set $l4
          local.get $l10
          i32.load
          local.set $l6
          loop  ;; label = @4
            local.get $l5
            local.get $l6
            local.get $p2
            i32.shr_u
            local.get $p1
            i32.load
            local.tee $l6
            local.get $l4
            i32.shl
            i32.or
            i32.store
            local.get $p1
            i32.const 4
            i32.add
            local.set $p1
            local.get $l5
            i32.const 4
            i32.add
            local.tee $l5
            local.get $l3
            i32.lt_u
            br_if 0 (;@4;)
            br 2 (;@2;)
          end
        end
        local.get $l8
        i32.const 1
        i32.lt_s
        br_if 0 (;@2;)
        local.get $l9
        local.set $p1
        loop  ;; label = @3
          local.get $l5
          local.get $p1
          i32.load
          i32.store
          local.get $p1
          i32.const 4
          i32.add
          local.set $p1
          local.get $l5
          i32.const 4
          i32.add
          local.tee $l5
          local.get $l3
          i32.lt_u
          br_if 0 (;@3;)
        end
      end
      local.get $l7
      i32.const 3
      i32.and
      local.set $p2
      local.get $l9
      local.get $l8
      i32.add
      local.set $p1
    end
    block  ;; label = @1
      local.get $p2
      i32.eqz
      br_if 0 (;@1;)
      local.get $l3
      local.get $p2
      i32.add
      local.set $l5
      loop  ;; label = @2
        local.get $l3
        local.get $p1
        i32.load8_u
        i32.store8
        local.get $p1
        i32.const 1
        i32.add
        local.set $p1
        local.get $l3
        i32.const 1
        i32.add
        local.tee $l3
        local.get $l5
        i32.lt_u
        br_if 0 (;@2;)
      end
    end
    local.get $p0)
  (table $T0 1 1 funcref)
  (memory $memory 16)
  (global $__stack_pointer (mut i32) (i32.const 1048576))
  (global $__data_end i32 (i32.const 1048576))
  (global $__heap_base i32 (i32.const 1048576))
  (export "memory" (memory $memory))
  (export "main" (func $main))
  (export "__data_end" (global $__data_end))
  (export "__heap_base" (global $__heap_base)))
