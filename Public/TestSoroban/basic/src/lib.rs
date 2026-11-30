#![no_std]
use soroban_sdk::{contract, contractimpl, Env};
use cvlr::nondet;
use cvlr::cvlr_assert;

#[soroban_sdk::contracttype]
#[derive(Clone, Debug)]
pub struct SomeStruct {
    pub state: u32,
}

pub(crate) fn panic_inside(
    _env: &Env,
    cr: &mut SomeStruct,
) {
    if cr.state == 1 {
        panic!("credit limit 0");
    }
    cr.state = 999999;
}

#[contract]
pub struct Huma;

#[contractimpl]
impl Huma {

    pub fn not_working_panic_test(
        env: &Env,
        cr: SomeStruct,
        y: u32,
    ) {
        let mut cr = cr.clone();
        panic_inside(env, &mut cr);
        cvlr_assert!(cr.state == y);
    }

    pub fn no_clone (
        env: &Env,
        mut cr: SomeStruct,
        y: u32,
    ) {
        panic_inside(env, &mut cr);
        cvlr_assert!(cr.state == y);
    }

    pub fn working_panic_test(
        env: &Env,
        cr: u32,
        y: u32,
    ) {
        let mut cr = SomeStruct { state: cr };
        panic_inside(env, &mut cr);
        cvlr_assert!(cr.state == y);
    }
    pub fn just_here(w: u32) -> u32 {
        w + 1
    }
}

fn spec_entrypt(env : &soroban_sdk::Env) {
    let nd1: u32 = nondet();
    let nd2: u32 = nondet();
    Huma::working_panic_test(&env, nd1, nd2);
}

#[allow(improper_ctypes_definitions)]
#[export_name = "sunbeam_entrypt"]
pub extern fn entrypt(env: soroban_sdk::Env) {
   spec_entrypt(&env)
}
