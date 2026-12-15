methods {
    function xorOne(uint256) external returns (uint256) envfree;
    function oneXor(uint256) external returns (uint256) envfree;
    function xorBit8(uint256) external returns (uint256) envfree;
    function flipLowByte(uint256) external returns (uint256) envfree;
    function flipLowByteTwice(uint256) external returns (uint256) envfree;
}

rule xorOneFlipsTheLowBit(uint256 x) {
    assert to_mathint(xorOne(x)) == (x % 2 == 0 ? x + 1 : x - 1);
}

rule oneXorFlipsTheLowBit(uint256 x) {
    assert to_mathint(oneXor(x)) == (x % 2 == 0 ? x + 1 : x - 1);
}

rule xorWithBit8FlipsBit8(uint256 x) {
    assert to_mathint(xorBit8(x)) == ((x / 256) % 2 == 0 ? x + 256 : x - 256);
}

rule flipLowByteKeepsTheHighBytes(uint256 id) {
    uint256 flipped = flipLowByte(id);
    assert flipped / 256 == id / 256;
    assert flipped != id;
}

rule flipLowByteTwiceIsIdentity(uint256 id) {
    assert flipLowByteTwice(id) == id;
}

// Must stay violated: x ^ 1 is x - 1 for odd x.
rule xorOneIsNotAlwaysPlusOne(uint256 x) {
    assert to_mathint(xorOne(x)) == x + 1;
}
