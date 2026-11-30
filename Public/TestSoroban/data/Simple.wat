(module $datamodule
  (type $t0 (func))
  (type $t1 (func (param i32)))
  (type $t2 (func (param i64)))
  (import "env" "CERTORA_assert_c" (func $f0 (type $t1)))
  (memory $m0 65535)
  (func $f1 (type $t0)
    (local $l0 i32) (local $l1 i32)
    i32.const 100
    i32.load
    local.set $l0
    i32.const 108
    i32.load
    local.tee $l1
    local.get $l0
    i32.eq
    call $f0
    return)
  (export "entrypt1" (func $f1))
  (data $d0 (i32.const 100) "0123456\11\22'\33''789ABCDEF"))
