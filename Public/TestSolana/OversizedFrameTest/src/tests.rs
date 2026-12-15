//! Rules whose frames are larger than the 4096-byte frame they are compiled for, with and without stack arguments

use core::hint::black_box;
use cvlr::prelude::*;

#[inline(never)]
fn read_and_add(buf: &[u8; 5000], i: usize, a: u64, b: u64, c: u64, d: u64) -> u64 {
    (buf[i] as u64).wrapping_add(a).wrapping_add(b).wrapping_add(c).wrapping_add(d)
}

#[inline(never)]
fn read_byte(buf: &[u8; 5000], i: usize) -> u64 {
    buf[i] as u64
}

// Expected to fail to encode with [6000] (plus [6002] warning) at the default stack size,
// and to pass with [6002] warning under "-solanaStackSize 8192"
#[rule]
pub fn rule_oversized_frame() {
    let mut buf = [0u8; 5000];
    buf[4500] = 7;
    let (a, b, c, d): (u64, u64, u64, u64) = (nondet(), nondet(), nondet(), nondet());
    let s = read_and_add(black_box(&buf), black_box(4500), a, b, c, d);
    cvlr_assert!(s == 7u64.wrapping_add(a).wrapping_add(b).wrapping_add(c).wrapping_add(d));
}

// Expected to fail to encode with [6000] (no [6003] warning) at the default stack size,
// and to pass with [6003] warning under "-solanaStackSize 8192"
#[rule]
pub fn rule_oversized_frame_no_stack_args() {
    let mut buf = [0u8; 5000];
    buf[4500] = 7;
    let v = read_byte(black_box(&buf), black_box(4500));
    cvlr_assert!(v == 7);
}

// Fits within the 4096-byte compiled frame: expected to pass at both stack sizes with no warning
#[rule]
pub fn rule_within_compiled_frame() {
    let mut buf = [0u8; 64];
    buf[10] = 7;
    let b = black_box(&buf);
    cvlr_assert!(b[black_box(10)] == 7);
}
