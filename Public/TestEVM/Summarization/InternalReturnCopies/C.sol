// SPDX-License-Identifier: UNLICENSED
pragma solidity >=0.8.10;

contract C {
    function pair(uint x) public pure returns (uint, uint) {
        return twice(x);
    }

    /// reads `x` again after the call
    function eqAfter(uint x) public pure returns (bool) {
        return id(x) == x;
    }

    function resultAndArg(uint x) public pure returns (uint, uint) {
        uint r = id(x);
        return (r, x);
    }

    function constPair(uint x) public pure returns (uint, uint) {
        return withFive(x);
    }

    /// the same value in both return positions
    function twice(uint t) internal pure returns (uint, uint) {
        return (t, t);
    }

    /// returns its argument
    function id(uint t) internal pure returns (uint) {
        return t;
    }

    function withFive(uint t) internal pure returns (uint, uint) {
        return (t, 5);
    }
}
