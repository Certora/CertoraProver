// SPDX-License-Identifier: MIT
pragma solidity ^0.8.0;

contract ScratchSlot {
    /// Frees a temporary allocation by moving the free-memory pointer back (a common gas pattern).
    function reclaim(uint256 n) external pure returns (uint256 len) {
        uint256 fmp;
        assembly { fmp := mload(0x40) }
        bytes memory tmp = new bytes(n);   // the free pointer moves up
        bytes memory tmp2 = new bytes(1);  // reads the moved pointer, so the move is not dead
        assembly { mstore(0x40, fmp) }     // and back down: frees both
        bytes memory again = new bytes(1); // reuses the freed memory: reads the restored pointer
        len = tmp.length + tmp2.length + again.length;
    }

    /// Borrows the free-pointer slot (0x40) as scratch and restores it, as gas-optimized hashing does.
    function scratch(uint256 x) external pure returns (uint256 r) {
        assembly {
            let fmp := mload(0x40)
            mstore(0x40, x)
            r := mload(0x40)
            mstore(0x40, fmp)
        }
    }
}
