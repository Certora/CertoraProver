#![no_std]
use soroban_sdk::{contract, contractimpl, log, symbol_short, Env, Symbol};

const COUNTER: Symbol = symbol_short!("COUNTER");

// spec lang
extern "C" {
    fn CERTORA_assert_c(_c: bool);
    fn CERTORA_assume_c(_c: bool);
}

#[allow(non_snake_case)]
pub fn CERTORA_assert_impl(c: bool) {
    unsafe {
        CERTORA_assert_c(c);
    }
}

#[inline(never)]
#[allow(non_snake_case)]
pub fn CERTORA_assert(c: bool) {
    CERTORA_assert_impl(c)
}

#[allow(non_snake_case)]
pub fn CERTORA_assume_impl(c: bool) {
    unsafe {
        CERTORA_assume_c(c);
    }
}

#[inline(never)]
#[allow(non_snake_case)]
pub fn CERTORA_assume(c: bool) {
    CERTORA_assume_impl(c)
}

#[contract]
pub struct IncrementContract;

#[contractimpl]
impl IncrementContract {
    /// Increment increments an internal counter, and returns the value.
    pub fn increment(env: Env) -> u32 {
        // Get the current count.
        let mut count: u32 = env.storage().instance().get(&COUNTER).unwrap_or(0); // If no value set, assume 0.
        log!(&env, "count: {}", count);

        // Increment the count.
        count += 1;

        // Save the count.
        env.storage().instance().set(&COUNTER, &count);

        // The contract instance will be bumped to have a lifetime of at least 100 ledgers if the current expiration lifetime at most 50.
        // If the lifetime is already more than 100 ledgers, this is a no-op. Otherwise,
        // the lifetime is extended to 100 ledgers. This lifetime bump includes the contract
        // instance itself and all entries in storage().instance(), i.e, COUNTER.
        env.storage().instance().extend_ttl(50, 100);

        // Return the count to the caller.
        count
    }

    pub fn verify_increment_gt_one(env: Env) {
		let c1 = Self::increment(env);
		CERTORA_assert(c1 > 1); // wrong!
	}

	pub fn verify_increment_geq_one(env: Env) {
		let c1 = Self::increment(env);
        CERTORA_assert(c1 >= 1);

	}

    pub fn verify_increment(env: Env) {
		let c1 = Self::increment(env.clone());
		let c2 = Self::increment(env.clone());
		CERTORA_assert(c2 == c1 + 1);
	}

    pub fn verify_increment_2(env: Env) {
		let c1 = Self::increment(env.clone());
		let c2 = Self::increment(env.clone());
		CERTORA_assert(c1 <= c2);
	}

}
