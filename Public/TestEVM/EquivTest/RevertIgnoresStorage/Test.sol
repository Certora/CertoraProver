contract A {
	uint a;
	function foo() external {
		a = 3;
		revert("oh no");
	}
}

contract B {
	uint a;
	function foo() external {
		revert("oh no");
	}
}
