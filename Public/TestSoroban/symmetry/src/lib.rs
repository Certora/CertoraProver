#![no_std]
use soroban_sdk::*;
use cvlr::*;
use cvlr_soroban::*;
use cvlr_soroban_derive::rule;


#[contracttype]
#[derive(PartialEq, Eq)]
struct T {
    x: u64,
    y: Address,
}

impl nondet::Nondet for T {
    fn nondet() -> Self {
        Self {
            x: nondet(),
            y: nondet_address(),
        }
    }
}

#[rule]
pub fn nondet_ok(e: Env) {
    let k = nondet();
    let a = nondet_address();
    e.storage().persistent().set::<u32, Address>(&k, &a);
    cvlr_satisfy!(true);
}

#[rule]
pub fn non_obj_ok(e: Env) {
    let k = u64::try_from_val(
        &e,
        &Val::from_payload((1234 << 32) | 6)
    ).unwrap();
    let v = nondet();
    e.storage().persistent().set::<u64, u64>(&k, &v);
    cvlr_satisfy!(true);
}

#[rule]
pub fn obj_fail(e: Env) {
    let k = u64::try_from_val(
        &e,
        &Val::from_payload((1234 << 32) | 64)
    ).unwrap();
    let v = nondet();
    e.storage().persistent().set::<u64, u64>(&k, &v);
    cvlr_satisfy!(true);
}

#[rule]
pub fn nondet_struct_ok(e: Env) {
    let k = nondet();
    let t = nondet();
    e.storage().persistent().set::<u32, T>(&k, &t);
    cvlr_satisfy!(true);
}

#[rule]
pub fn compare_ok(e: Env) {
    let k1 = nondet();
    let k2 = nondet();
    let v1 = e.storage().persistent().get::<u32, u64>(&k1);
    let v2 = e.storage().persistent().get::<u32, u64>(&k2);
    cvlr_satisfy!(v1 == v2);
}

#[rule]
pub fn get_payload_bad(e: Env) {
    let a = nondet_address();
    let v = e.storage().persistent().get::<Address, Val>(&a).unwrap();
    let addr_payload =
        (0x1234 << 32)| (soroban_env_guest::Tag::AddressObject.val_const() as u64);
    cvlr_satisfy!(v.get_payload() == addr_payload);
}

#[rule]
pub fn get_tag_ok(e: Env) {
    let a = nondet_address();
    let v = e.storage().persistent().get::<Address, Val>(&a).unwrap();
    cvlr_satisfy!(v.get_tag() == soroban_env_guest::Tag::U32Val);
}

#[rule]
pub fn payload_bad(e: Env) {
    let v = Val::from_payload((1234 << 8)|77);
    let a = Address::try_from_val(&e, &v).unwrap();
    e.storage().persistent().get::<Address, u32>(&a);
    cvlr_satisfy!(true);
}

#[rule]
pub fn payload_bad_join(e: Env) {
    let v = Val::from_payload((1234 << 8)|77);
    let a0 = nondet_address();
    let a1 = Address::try_from_val(&e, &v).unwrap();
    let b: bool = nondet();
    let a = if b { a0 } else { a1 };
    e.storage().persistent().get::<Address, u32>(&a);
    cvlr_satisfy!(true);
}
