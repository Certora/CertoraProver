# `memcpy` test

The goal of this test is to check that the compiler-emitted `memcpy` is
faithfully implemented by us. To do that, though, we need
to actually get the compiler's implementation.

I was able to generate the wasm file here by running:

``` sh
rustc --crate-type cdylib --target=wasm32-unknown-unknown lib.rs -C opt-level=z
```

but it is unclear how stable this result is.
