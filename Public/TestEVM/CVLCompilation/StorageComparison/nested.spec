using Basic as t;

// A ghost, so that whole-storage comparisons also compare a ghost mapping.
ghost mapping(uint => mathint) written;

hook Sstore x uint v {
	written[v] = written[v] + 1;
}

/*
  Storage comparisons nested in an assertion. Each one is skolemized, also without grounding, because a counterexample
  needs the storages to differ there: an equality that the counterexample makes false, or an inequality it makes true.
*/

rule should_pass_implied_equality(uint y, env e) {
	storage init = lastStorage;
	t.maybeRevert@withrevert(e, y);
	assert lastReverted => init == lastStorage;
}

rule should_pass_inequality_on_the_left(uint y, env e) {
	storage init = lastStorage;
	t.maybeRevert@withrevert(e, y);
	assert init != lastStorage => !lastReverted;
}

rule should_pass_negated_conjunction(uint y, env e) {
	storage init = lastStorage;
	t.maybeRevert@withrevert(e, y);
	assert !(init != lastStorage && lastReverted);
}

rule should_pass_conjunction_of_contract_storages(uint y, env e) {
	storage init = lastStorage;
	t.maybeRevert@withrevert(e, y);
	assert (y == 0 || y == 3) => (init[t] == lastStorage[t] && init[nativeBalances] == lastStorage[nativeBalances]);
}

rule should_fail_implied_equality(uint y, env e) {
	storage init = lastStorage;
	t.maybeRevert@withrevert(e, y);
	assert y != 4 => init == lastStorage;
}

rule should_fail_inequality_on_the_left(uint y, env e) {
	storage init = lastStorage;
	t.maybeRevert@withrevert(e, y);
	assert init != lastStorage => lastReverted;
}

rule should_fail_conjunction_of_contract_storages(uint y, env e) {
	storage init = lastStorage;
	t.maybeRevert@withrevert(e, y);
	assert y != 3 => (init[t] == lastStorage[t] && init[nativeBalances] == lastStorage[nativeBalances]);
}
