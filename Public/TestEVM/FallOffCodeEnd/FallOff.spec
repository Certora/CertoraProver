methods {
    function set(uint256) external;
}

// The runtime code ends right after its SSTORE, without a STOP. The EVM treats running past the end of the code as
// STOP, so the call succeeds.
rule setDoesNotRevert(env e, uint256 x) {
    require e.msg.value == 0;
    set@withrevert(e, x);
    assert !lastReverted;
}
