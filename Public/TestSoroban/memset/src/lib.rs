//https://www.reddit.com/r/rust/comments/p0ul6b/when_zero_cost_abstractions_arent_zero_cost/
#[derive(Clone, Copy)]
pub struct WrappedByte(u8);

extern "C" {
    fn CERTORA_satisfy_c(_c: bool);
    fn CERTORA_assert_c(_c: bool);
}

#[inline(never)]
pub fn alloc(w: u8) -> [WrappedByte; 100] {
    [WrappedByte(w); 100]
}

#[no_mangle]
pub fn main(w: u8) {
    let v = alloc(w);
    unsafe { CERTORA_satisfy_c(true); }
}

#[no_mangle]
pub fn check(w: u8, i: u8) {
    let v = alloc(w);
    unsafe { CERTORA_assert_c(i >= 100 || v[i as usize].0 == w); }
}
