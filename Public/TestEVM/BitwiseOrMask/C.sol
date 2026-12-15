// SPDX-License-Identifier: GPL-3.0
pragma solidity ^0.8.0;

contract C {
    function orTen(uint256 x) external pure returns (uint256) {
        return x | 10;
    }
}
