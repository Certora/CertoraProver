//! Rules for `#[force]` in the summaries file: a forced summary applies to a call that the prover would otherwise
//! inline.
//!
//! Each callee is `#[inline(never)]` so that it is still a function in the executable, and each has a different body
//! so that LLVM does not merge them. The summary of each callee only says that the result is a number, so wherever the
//! summary applies the result is unconstrained and the assertion about it fails.

use cvlr::prelude::*;

/// Summarized with `#[force]` and not mentioned in the inlining file.
#[inline(never)]
fn forced_callee(x: u64) -> u64 {
    x.wrapping_add(1)
}

/// Summarized without `#[force]` and not mentioned in the inlining file.
#[inline(never)]
fn unforced_callee(x: u64) -> u64 {
    x.wrapping_add(2)
}

/// Summarized with `#[force]` and marked `#[inline]` in the inlining file.
#[inline(never)]
fn forced_over_inline_callee(x: u64) -> u64 {
    x.wrapping_add(3)
}

/// The forced summary applies, so the result of the call is unconstrained: the assertion fails.
#[rule]
pub fn rule_forced_summary_applies() {
    let x: u64 = nondet();
    let y = forced_callee(x);
    cvlr_assert!(y == x.wrapping_add(1));
}

/// The prover inlines the callee, so its summary does not apply: the assertion holds.
#[rule]
pub fn rule_unforced_summary_ignored() {
    let x: u64 = nondet();
    let y = unforced_callee(x);
    cvlr_assert!(y == x.wrapping_add(2));
}

/// `#[force]` takes priority over `#[inline]`, so the summary applies: the assertion fails.
#[rule]
pub fn rule_force_beats_inline() {
    let x: u64 = nondet();
    let y = forced_over_inline_callee(x);
    cvlr_assert!(y == x.wrapping_add(3));
}
