// Code may lower the free-memory pointer: restoring a saved pointer, or borrowing the slot 0x40 as scratch. An assumed
// monotonicity of such a write makes every path through it infeasible, and these rules then verify vacuously.
methods {
    function reclaim(uint256) external returns (uint256) envfree;
    function scratch(uint256) external returns (uint256) envfree;
}

// Must be violated: reclaim(n) returns for every small n.
rule reclaimReturns(uint256 n) {
    require n > 0 && n < 100;
    reclaim(n);
    assert false;
}

// Must be violated: scratch(x) returns for every x < 0x80.
rule scratchReturns(uint256 x) {
    require x < 0x80;
    scratch(x);
    assert false;
}
