(module $soroban_cross_contract_b_contract.wasm
  (type $t0 (func (param i64 i64) (result i64)))
  (type $t1 (func (param i64 i64 i64) (result i64)))
  (type $t2 (func (param i32)))
  (type $t3 (func))
  (import "b" "j" (func $_ZN17soroban_env_guest5guest3buf29symbol_new_from_linear_memory17h1b10185ed51dfdffE (type $t0)))
  (import "v" "g" (func $_ZN17soroban_env_guest5guest3vec26vec_new_from_linear_memory17h664d86025c0075f7E (type $t0)))
  (import "d" "_" (func $_ZN17soroban_env_guest5guest4call4call17hb0d0689a243ccc6dE (type $t1)))
  (func $add_with (type $t1) (param $p0 i64) (param $p1 i64) (param $p2 i64) (result i64)
    (local $l3 i32) (local $l4 i64) (local $l5 i32) (local $l6 i64) (local $l7 i32)
    global.get $__stack_pointer
    i32.const 32
    i32.sub
    local.tee $l3
    global.set $__stack_pointer
    block  ;; label = @1
      local.get $p0
      i64.const 255
      i64.and
      i64.const 77
      i64.ne
      br_if 0 (;@1;)
      local.get $p1
      i64.const 255
      i64.and
      i64.const 4
      i64.ne
      br_if 0 (;@1;)
      local.get $p2
      i64.const 255
      i64.and
      i64.const 4
      i64.ne
      br_if 0 (;@1;)
      i64.const 0
      local.set $l4
      i32.const -3
      local.set $l5
      block  ;; label = @2
        block  ;; label = @3
          block  ;; label = @4
            loop  ;; label = @5
              local.get $l5
              i32.eqz
              br_if 1 (;@4;)
              i64.const 1
              local.set $l6
              block  ;; label = @6
                local.get $l5
                i32.const 1048579
                i32.add
                i32.load8_u
                local.tee $l7
                i32.const 95
                i32.eq
                br_if 0 (;@6;)
                local.get $l7
                i64.extend_i32_u
                local.set $l6
                block  ;; label = @7
                  local.get $l7
                  i32.const -48
                  i32.add
                  i32.const 10
                  i32.lt_u
                  br_if 0 (;@7;)
                  block  ;; label = @8
                    local.get $l7
                    i32.const -65
                    i32.add
                    i32.const 26
                    i32.lt_u
                    br_if 0 (;@8;)
                    local.get $l7
                    i32.const -97
                    i32.add
                    i32.const 25
                    i32.gt_u
                    br_if 5 (;@3;)
                    local.get $l6
                    i64.const -59
                    i64.add
                    local.set $l6
                    br 2 (;@6;)
                  end
                  local.get $l6
                  i64.const -53
                  i64.add
                  local.set $l6
                  br 1 (;@6;)
                end
                local.get $l6
                i64.const -46
                i64.add
                local.set $l6
              end
              local.get $l5
              i32.const 1
              i32.add
              local.set $l5
              local.get $l6
              local.get $l4
              i64.const 6
              i64.shl
              i64.or
              local.set $l4
              br 0 (;@5;)
            end
          end
          local.get $l4
          i64.const 8
          i64.shl
          i64.const 14
          i64.or
          local.set $l6
          br 1 (;@2;)
        end
        i32.const 1048576
        i64.extend_i32_u
        i64.const 32
        i64.shl
        i64.const 4
        i64.or
        i64.const 12884901892
        call $_ZN17soroban_env_guest5guest3buf29symbol_new_from_linear_memory17h1b10185ed51dfdffE
        local.set $l6
      end
      local.get $l3
      local.get $p2
      i64.const -4294967292
      i64.and
      i64.store offset=8
      local.get $l3
      local.get $p1
      i64.const -4294967292
      i64.and
      i64.store
      i32.const 0
      local.set $l5
      block  ;; label = @2
        loop  ;; label = @3
          block  ;; label = @4
            local.get $l5
            i32.const 16
            i32.ne
            br_if 0 (;@4;)
            i32.const 0
            local.set $l5
            block  ;; label = @5
              loop  ;; label = @6
                local.get $l5
                i32.const 16
                i32.eq
                br_if 1 (;@5;)
                local.get $l3
                i32.const 16
                i32.add
                local.get $l5
                i32.add
                local.get $l3
                local.get $l5
                i32.add
                i64.load
                i64.store
                local.get $l5
                i32.const 8
                i32.add
                local.set $l5
                br 0 (;@6;)
              end
            end
            local.get $p0
            local.get $l6
            local.get $l3
            i32.const 16
            i32.add
            i64.extend_i32_u
            i64.const 32
            i64.shl
            i64.const 4
            i64.or
            i64.const 8589934596
            call $_ZN17soroban_env_guest5guest3vec26vec_new_from_linear_memory17h664d86025c0075f7E
            call $_ZN17soroban_env_guest5guest4call4call17hb0d0689a243ccc6dE
            local.tee $l6
            i64.const 255
            i64.and
            i64.const 4
            i64.ne
            br_if 2 (;@2;)
            local.get $l3
            i32.const 32
            i32.add
            global.set $__stack_pointer
            local.get $l6
            i64.const -4294967292
            i64.and
            return
          end
          local.get $l3
          i32.const 16
          i32.add
          local.get $l5
          i32.add
          i64.const 2
          i64.store
          local.get $l5
          i32.const 8
          i32.add
          local.set $l5
          br 0 (;@3;)
        end
      end
      local.get $l3
      i32.const 16
      i32.add
      call $_ZN4core6result13unwrap_failed17h4ed86702351a3017E
      unreachable
    end
    unreachable
    unreachable)
  (func $_ZN4core6result13unwrap_failed17h4ed86702351a3017E (type $t2) (param $p0 i32)
    call $_ZN4core9panicking9panic_fmt17h5c7ce52813e94bcdE
    unreachable)
  (func $_ZN4core9panicking9panic_fmt17h5c7ce52813e94bcdE (type $t3)
    unreachable
    unreachable)
  (func $_ (type $t3))
  (memory $memory 17)
  (global $__stack_pointer (mut i32) (i32.const 1048576))
  (global $__data_end i32 (i32.const 1048579))
  (global $__heap_base i32 (i32.const 1048592))
  (export "memory" (memory $memory))
  (export "add_with" (func $add_with))
  (export "_" (func $_))
  (export "__data_end" (global $__data_end))
  (export "__heap_base" (global $__heap_base))
  (data $.rodata (i32.const 1048576) "add"))
