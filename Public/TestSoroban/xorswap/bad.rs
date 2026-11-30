#![no_std]
use soroban_sdk::{contract, contractimpl, log, symbol_short, Env, Symbol};

extern "C" {
    fn CERTORA_assert_c(_c: bool);
}

#[allow(non_snake_case)]
pub fn CERTORA_assert_impl(c: bool) {
    unsafe { CERTORA_assert_c(c); }
}

#[inline(never)]
#[allow(non_snake_case)]
pub fn CERTORA_assert(c: bool){
    CERTORA_assert_impl(c)
}

#[contract]
pub struct XorContract;

#[contractimpl]
impl XorContract {
    pub fn xorswap(env: Env, a: u32, b: u32) -> u32 {
        let mut x = a;
        let mut y = b;
        x = x ^ y;
        y = y ^ x;
        y = x ^ y;
        x = x ^ y;
        x = x ^ y;
        return x
    }

    pub fn verify_xorswap(env: Env, a: u32, b: u32) {
		let x = Self::xorswap(env.clone(), a, b);
		CERTORA_assert(x == b);
	}
}
