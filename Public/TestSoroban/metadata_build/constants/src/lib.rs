#![no_std]

/// The constant the contract hands out. It lives in a sibling crate so that building the contract
/// needs a path dependency its own `[package.metadata.certora] sources` never mentions.
pub const ANSWER: u32 = 42;
