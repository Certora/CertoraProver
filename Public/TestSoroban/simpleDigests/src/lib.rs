#![no_std]
use soroban_sdk::*;
use cvlr::*;

#[contracttype]
pub enum PosDataKey {
    AsdfAsdfAsdf(Address),
    // B(Address),
    Positions(u64),
    // C(Address),
}

#[contracttype]
pub struct Positions {
    pub liabilities: Map<u32, i128>,
    pub collateral: Map<u32, i128>,
}

#[no_mangle]
pub fn empty_map(env: &Env) {
    let m1: Map<u32, u32> = soroban_sdk::map![env];
    let m2 = soroban_sdk::map![env];
    cvlr_assert!(m1 == m2);
}

#[no_mangle]
pub fn position_identity(env: &Env, user1: u64, user2: u64) {
    let key1 = PosDataKey::Positions(user1);
    let x1 = env.storage().persistent().get::<_, Positions>(&key1).unwrap();
    let key2 = PosDataKey::Positions(user2);
    let x2 = env.storage().persistent().get::<_, Positions>(&key2).unwrap();
    cvlr_assert!(
        user1 != user2 ||
        x1.liabilities.get(0) == x2.liabilities.get(0)
    );
}
