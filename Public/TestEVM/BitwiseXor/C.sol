// SPDX-License-Identifier: GPL-3.0
pragma solidity ^0.8.0;

contract C {
    uint256 constant OUTCOME_MASK = 0xff;

    function xorOne(uint256 x) external pure returns (uint256) {
        return x ^ 1;
    }

    function oneXor(uint256 x) external pure returns (uint256) {
        return 1 ^ x;
    }

    function xorBit8(uint256 x) external pure returns (uint256) {
        return x ^ 0x100;
    }

    /// Flips the low bit of the low byte of `id` and keeps the other bytes.
    function flipLowByte(uint256 id) public pure returns (uint256) {
        return (id & ~OUTCOME_MASK) | (((id & OUTCOME_MASK) ^ 1) & OUTCOME_MASK);
    }

    function flipLowByteTwice(uint256 id) external pure returns (uint256) {
        return flipLowByte(flipLowByte(id));
    }
}
