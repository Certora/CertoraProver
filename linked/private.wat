(module
  (import "v" "g" (func $vec (param i64 i64) (result i64)))
  (memory 1)
  (func (export "empty") (result i64)
    (drop (call $vec (i64.const 4) (i64.const 4))) (i64.const 2)))
