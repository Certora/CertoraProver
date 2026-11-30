(module $brtable
  (type $t0 (func))
  (type $t1 (func (param i32)))
  (import "env" "CERTORA_assert_c" (func $f0 (type $t1)))
  (export "entry" (func $f1))
  (func $f1 (type $t0)
    (local $l0 i32)
    i32.const 0
    local.set $l0
    block ;; label = @1
      block ;; label = @2
        local.get $l0
        br_table 1 (;@1;) 0 (;@2;)
      end
    end
    block ;; label = @3
      block ;; label = @4
        local.get $l0
        br_table 1 (;@3;) 0 (;@4;)
      end
      i32.const 0
      call $f0
    end
    return
    )
)
