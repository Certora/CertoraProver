methods {
    function pair(uint) external returns (uint, uint) envfree;
    function eqAfter(uint) external returns (bool) envfree;
    function resultAndArg(uint) external returns (uint, uint) envfree;
    function constPair(uint) external returns (uint, uint) envfree;
    function twice(uint) internal returns (uint, uint) => NONDET;
    function id(uint) internal returns (uint) => NONDET;
    function withFive(uint) internal returns (uint, uint) => NONDET;
}

/// the summary gives each return position its own value, though the body returns one value in both
rule positionsAreIndependent(uint x) {
    uint a; uint b;
    (a, b) = pair(x);
    satisfy a != b;
}

/// the summarized result is not tied to the argument
rule resultCanDifferFromArg(uint x) {
    satisfy !eqAfter(x);
}

/// the summary does not write over the argument
rule argIsUnchanged(uint x) {
    uint r; uint y;
    (r, y) = resultAndArg(x);
    assert y == x;
}

rule constantPositionIsSummarized(uint x) {
    uint a; uint b;
    (a, b) = constPair(x);
    satisfy b != 5;
}
