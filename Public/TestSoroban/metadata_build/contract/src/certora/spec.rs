use cvlr::cvlr_assert;
use cvlr_soroban_derive::rule;
use soroban_sdk::Env;

use crate::MetadataBuildContract;

#[rule]
fn answer_is_42(e: Env) {
    cvlr_assert!(MetadataBuildContract::answer(e) == 42);
}
