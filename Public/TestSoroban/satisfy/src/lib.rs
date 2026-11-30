// Compile with:
// rustc -C strip=none satisfy.rs --target=wasm32-unknown-unknown --crate-type cdylib
extern "C" {
    fn CERTORA_satisfy_c(b: bool);
}

#[no_mangle]
pub fn sanity() {
    unsafe {
        CERTORA_satisfy_c(true);
    }
}
