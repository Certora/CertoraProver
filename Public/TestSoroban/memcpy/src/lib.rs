#[derive(Default)]
#[repr(Rust)]
struct T {
    a: u128,
    b: u64,
    c: u8,
    x: bool,
    y: u128,
    z: u32,
}

extern "C" {
    fn CERTORA_assert_c(_c: bool);
    fn CERTORA_assume_c(_c: bool);
}

#[no_mangle]
pub extern "C" fn main(t1: &T) {
    let cpy = T {
        a: t1.a,
        b: t1.b,
        c: t1.c,
        x: t1.x,
        y: t1.y,
        z: t1.z,
    };
    let a = return_t(cpy);
    let b = t1;
    unsafe {
        CERTORA_assert_c(a.a == b.a);
        CERTORA_assert_c(a.b == b.b);
        CERTORA_assert_c(a.c == b.c);
        CERTORA_assert_c(a.x == b.x);
        CERTORA_assert_c(a.y == b.y);
        CERTORA_assert_c(a.z == b.z);
    }
}

#[inline(never)]
fn return_t(t1: T) -> T {
    let t = t1;
    return t;
}
