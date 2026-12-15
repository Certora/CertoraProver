methods {
    function orTen(uint256) external returns (uint256) envfree;
}

// 10 is 0b1010. Below 2 no bit of x meets a bit of 10, so `|` is `+`.
rule orTenIsPlusBelowTwo(uint256 x) {
    require x < 2;
    assert to_mathint(orTen(x)) == x + 10;
}

// Must stay violated: 2 | 10 is 10, not 12.
rule orTenIsNotPlusBelowFour(uint256 x) {
    require x < 4;
    assert to_mathint(orTen(x)) == x + 10;
}
