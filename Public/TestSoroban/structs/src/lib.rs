#![no_std]
use soroban_sdk::{contract, contractimpl, Env};
use cvlr::nondet;
use cvlr::cvlr_assert;

#[soroban_sdk::contracttype]
pub struct A {
    pub xfield: u64,
    pub yfield: B,
}

#[soroban_sdk::contracttype]
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum B {
    S1 = 1, S2 = 2
}

pub fn get(env: &Env, key: u64) -> Option<A> {
    env.storage().persistent().get(&key)
}
pub fn put(env: &Env, key: u64, a: &A) {
    env.storage().persistent().set(&key, a)
}

#[no_mangle]
#[inline(never)]
pub fn structs_fail(
    env: Env,
    key: u64
) {
    let ao = get(&env, key);
    let bo = get(&env, key);
    let a = ao.unwrap();
    match a.yfield {
        B::S1 => {},
        _ => panic!("Nope")
    }
    cvlr_assert!(bo.is_some());
    cvlr_assert!(bo.unwrap().yfield == B::S2);
}

#[no_mangle]
#[inline(never)]
pub fn structs_pass(
    env: Env,
    key: u64
) {
    let ao = get(&env, key);
    let bo = get(&env, key);
    let a = ao.unwrap();
    match a.yfield {
        B::S1 => {},
        _ => panic!("Nope")
    }
    cvlr_assert!(bo.is_some());
    cvlr_assert!(bo.unwrap().yfield == B::S1);
}
