// Compile with:
// rustc -C strip=none rules.rs --target=wasm32-unknown-unknown --crate-type cdylib
extern "C" {
    fn CERTORA_assert_c(b: bool);
}

#[no_mangle]
fn rule1() {
    unsafe {
        CERTORA_assert_c(true);
    }
}

#[no_mangle]
fn rule2() {
    unsafe {
        CERTORA_assert_c(true);
    }
}


#[no_mangle]
pub fn rule3() {
    unsafe {
        CERTORA_assert_c(true);
    }
}

// "rule1\0rule2\0rule3\0"
#[cfg_attr(target_family = "wasm", link_section = "certora_rules")]
pub static RULES: [u8;18] = [
    114, 117, 108, 101, 49, 0,
    114, 117, 108, 101, 50, 0,
    114, 117, 108, 101, 51, 0,
];
