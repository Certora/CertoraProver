#![no_std]
use soroban_sdk::*;
use cvlr::cvlr_assert;
use cvlr::nondet;

#[no_mangle]
#[inline(never)]
fn mult(x: u128, y: u128) -> u128 {
    return x * y;
}



#[no_mangle]
#[inline(never)]
fn mult_s(x: i128, y: i128) -> i128 {
    return x * y;
}

#[no_mangle]
#[inline(never)]
fn div(x: u128, y: u128) -> u128 {
    return x / y;
}

#[no_mangle]
#[inline(never)]
fn signed_mod(x: i128, y: i128) -> i128 {
    return x % y;
}

#[no_mangle]
#[inline(never)]
fn signed_div(x: i128, y: i128) -> i128 {
    return x / y;
}

#[no_mangle]
#[inline(never)]
fn sunbeam_250_mult_120_30000() {
    let res = mult(250, 120);
    cvlr_assert!(res == 30000);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_250_mult_120_20000() {
    let res = mult(250, 120);
    cvlr_assert!(res == 20000);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_big_mult_ok() {
    let res = mult(4294967298, 4294967299);
    cvlr_assert!(res == 18446744095184388102);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_big_mult_bad() {
    let res = mult(4294967298, 4294967299);
    cvlr_assert!(res == 190);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_mult_positive_no_overflow() {
    let res = mult_s(i128::MAX / 2, 2);
    cvlr_assert!(res == (i128::MAX / 2) * 2);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_mult_positive_with_overflow() {
    let res = mult_s((i128::MAX / 2) + 1, 2);
    // should trap before this point
    cvlr_assert!(res != ((i128::MAX / 2) + 1) << 1);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_mult_negative_no_overflow() {
    let res = mult_s(i128::MIN / 2, 2);
    cvlr_assert!(res == (i128::MIN / 2) * 2);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_mult_negative_with_overflow() {
    let res = mult_s((i128::MIN / 2) - 1, 2);
    // should trap before this point
    cvlr_assert!(res != ((i128::MIN / 2) - 1) << 1);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_mult_small_negative() {
    // A negative product whose low 64 bits are not zero
    let res = mult_s(-5, 3);
    cvlr_assert!(res == -15);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_mult_small_negative_wrong() {
    let res = mult_s(-5, 3);
    // -15 + 2^64: what the __muloti4 summary gave when it rounded the high word toward zero
    cvlr_assert!(res == 18446744073709551601);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_mult_negative_times_positive() {
    let a = nondet::<i64>() as i128;
    let b = nondet::<i64>() as i128;
    if a < 0 && b > 0 {
        cvlr_assert!(mult_s(a, b) < 0);
    }
}

#[no_mangle]
#[inline(never)]
fn sunbeam_250_div_120_2() {
    let res = div(250, 120);
    cvlr_assert!(res == 2);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_250_div_120_1() {
    let res = div(250, 120);
    cvlr_assert!(res == 1);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_big_div_ok() {
    let res = div(4294967929897, 294967929897);
    cvlr_assert!(res == 14);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_big_div_bad() {
    let res = div(4294967929897, 294967929897);
    cvlr_assert!(res == 1);
}


#[no_mangle]
#[inline(never)]
fn sunbeam_250_signed_div_neg120_neg2() {
    let res = signed_div(250, -120);
    cvlr_assert!(res == -2);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_250_signed_div_neg120_1() {
    let res = signed_div(250, -120);
    cvlr_assert!(res == 1);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_big_signed_div_ok() {
    let res = signed_div(4294967929897, -294967929897);
    cvlr_assert!(res == -14);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_big_signed_div_bad() {
    let res = signed_div(4294967929897, -294967929897);
    cvlr_assert!(res == -100);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_250_signed_mod_neg120_10() {
    let res = signed_mod(250, -120);
    cvlr_assert!(res == 10);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_250_signed_mod_neg120_2() {
    let res = signed_mod(250, -120);
    cvlr_assert!(res == 2);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_big_signed_mod_ok() {
    let res = signed_mod(4294967929897, -294967929897);
    cvlr_assert!(res == 165416911339);
}

#[no_mangle]
#[inline(never)]
fn sunbeam_big_signed_mod_bad() {
    let res = signed_mod(4294967929897, -294967929897);
    cvlr_assert!(res == -14);
}
