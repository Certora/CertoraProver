//! Rules whose TAC encoding hits an internal Prover error, next to rules that encode fine.
//! An internal error in one rule must only fail that rule: the other rules keep their verdicts.

use cvlr::prelude::*;
use std::alloc::{alloc, Layout};

extern "C" {
    fn CVT_nondet_solana_account_space(size: usize) -> *mut u8;
}

fn alloc_addr(size: usize) -> usize {
    let ptr = unsafe { alloc(Layout::from_size_align(size, 8).unwrap()) };
    cvlr_assume!(!ptr.is_null());
    ptr as usize
}

/// Three 16 KB allocations do not fit in the 32 KB heap, so the TAC heap allocator runs out of memory.
#[rule]
pub fn rule_heap_exhausted() {
    let a = alloc_addr(16 * 1024);
    let b = alloc_addr(16 * 1024);
    let c = alloc_addr(16 * 1024);
    cvlr_assert!(a < b);
    cvlr_assert!(b < c);
}

/// The TAC encoding needs the size of a nondet account to be a constant.
#[rule]
pub fn rule_nondet_account_space_unknown_size() {
    let size: usize = nondet();
    let x: u64 = nondet();
    unsafe {
        let ptr = CVT_nondet_solana_account_space(size) as *mut u64;
        *ptr = x;
        cvlr_assert!(*ptr == x);
    }
}

/// Encoded after [rule_heap_exhausted] ran out of heap: verifies only if each rule gets its own heap allocator.
#[rule]
pub fn rule_heap_fits() {
    let a = alloc_addr(8 * 1024);
    let b = alloc_addr(8 * 1024);
    cvlr_assert!(a < b);
}

#[rule]
pub fn rule_heap_fits_fail() {
    let a = alloc_addr(8 * 1024);
    let b = alloc_addr(8 * 1024);
    cvlr_assert!(b < a);
}
