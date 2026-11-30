#![no_std]
use soroban_sdk::{contract, contractimpl, Env};

#[cfg(feature = "certora")]
mod certora;

#[contract]
pub struct MetadataBuildContract;

#[contractimpl]
impl MetadataBuildContract {
    /// Returns the constant defined in the sibling `constants` crate.
    pub fn answer(_env: Env) -> u32 {
        constants::ANSWER
    }
}
