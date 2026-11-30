/*
 *     The Certora Prover
 *     Copyright (C) 2025  Certora Ltd.
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, version 3 of the License.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package sbf.dwarf

import annotations.PollutesGlobalState
import datastructures.stdcollections.*
import dwarf.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import sbf.disassembler.SbfRegister

@OptIn(PollutesGlobalState::class)
class FrameVariablesTest {
    private val u64Id = RustTypeId(1UL, 0UL)
    private val vaultId = RustTypeId(2UL, 0UL)

    /** `struct Vault { shares: u64, tokens: u64 }` */
    private val vault = RustType.Struct(
        name = "Vault",
        fields = setOf(
            StructField("shares", Offset(0UL), u64Id),
            StructField("tokens", Offset(8UL), u64Id),
        ),
        parsed_byte_size = 16UL,
    )

    @BeforeEach
    fun setUp() {
        RustType.initializeRegistry(mapOf(u64Id to RustType.U64, vaultId to vault))
    }

    @AfterEach
    fun tearDown() {
        RustType.initializeRegistry(mapOf())
    }

    private fun variable(type: RustType, vararg operations: DWARFOperation) =
        SourceVariableDebugInformation("vault", type, AddressRange(0UL, 8UL), operations.toList())

    private fun inStack(offset: Long) = DWARFOperation.RegisterOffset(10U, offset, "")

    /** The offsets an access at `r10 + 32` names, with the variable or its pointer at `r10 + 24`. */
    private fun SourceVariableDebugInformation.atR10Plus32() =
        accessedOffsets(SbfRegister.R10, 32).map { it.first.offset }

    @Test
    fun referenceStoredOnTheStackDoesNotNameTheSlotsAfterIt() {
        // `vault: &Vault` is the 8-byte pointer at r10 + 24: r10 + 32 is another variable, not `vault.tokens`
        assertEquals(listOf<ULong>(), variable(RustType.Reference(vaultId), inStack(24)).atR10Plus32())
    }

    @Test
    fun structStoredOnTheStackNamesItsField() {
        assertEquals(listOf(8UL), variable(vault, inStack(24)).atR10Plus32())
    }

    @Test
    fun referenceComputedFromTheStackPointerNamesItsReferentsField() {
        // `vault: &Vault` is the address r10 + 24 itself, so r10 + 32 is `vault.tokens`
        assertEquals(
            listOf(8UL),
            variable(RustType.Reference(vaultId), inStack(24), DWARFOperation.StackValue).atR10Plus32()
        )
    }

    @Test
    fun referenceInARegisterNamesItsReferentsField() {
        assertEquals(
            listOf(8UL),
            variable(RustType.Reference(vaultId), DWARFOperation.Register(9U))
                .accessedOffsets(SbfRegister.R9, 8).map { it.first.offset }
        )
    }

    /** A u64 the frame holds at DWARF offset [offset] from address 0x100 on. */
    private fun u64InFrame(offset: Long) = Variable(
        listOf(AddressRange(0x100UL, 0x200UL)),
        listOf(DWARFOperationsList(listOf(DWARFOperation.RegisterOffset(10U, offset, "")), AddressRange(0x100UL, 0x200UL))),
        "x",
        u64Id
    )

    /**
     * DWARF puts `a` at `+56` and `b` at `+48` from the frame's bottom; the code stores them at `r10 - 8` and
     * `r10 - 16` and touches nothing lower, so the lowest access (`-16`) is not the bottom: `a` ends at `+64`.
     */
    @Test
    fun frameBaseIsBelowTheFramesVariables() {
        assertEquals(-64L, estimateFrameBase(listOf(-8L, -16L), { null }, listOf(u64InFrame(56), u64InFrame(48)), false))
    }

    @Test
    fun frameBaseIsTheLowestAccessWhenTheVariablesFitAboveIt() {
        assertEquals(-16L, estimateFrameBase(listOf(-8L, -12L), { null }, listOf(u64InFrame(0)), false))
    }

    /**
     * Two u64s become live right after stores of 8 bytes at `r10 - 384` and `r10 - 376`, where DWARF puts them at
     * `+8` and `+16`: the base is `-392`. The frame's lowest access, `r10 - 4072`, passes an argument of a call.
     */
    @Test
    fun frameBaseIsWhereVariablesAreStoredBeforeTheyBecomeLive() {
        val stores = mapOf(0x100UL to (-384L to 8), 0x180UL to (-376L to 8))
        val variables = listOf(u64InFrame(8), u64InFrameFrom(16, 0x180UL))
        assertEquals(-392L, estimateFrameBase(listOf(-4072L, -384L, -376L), stores::get, variables, true))
    }

    /** A caller's stack arguments at `r10 - 4072` in a 4 KiB frame are not its locals' bottom; they are in 8 KiB. */
    @Test
    fun theArgumentsOfCallsAreNotTheBottomOfTheFrame() {
        assertEquals(-16L, estimateFrameBase(listOf(-4072L, -16L, -8L), { null }, listOf(), true))
        assertEquals(-8184L, estimateFrameBase(listOf(-8184L, -4000L, -8L), { null }, listOf(), false))
        assertEquals(-4000L, estimateFrameBase(listOf(-8184L, -4000L, -8L), { null }, listOf(), true))
    }

    /** Without stack arguments, a deep local of a large frame is the bottom, whatever the configured frame size. */
    @Test
    fun deepLocalsAreNotArguments() {
        assertEquals(-4000L, estimateFrameBase(listOf(-4000L, -8L), { null }, listOf(), false))
    }

    private fun u64InFrameFrom(offset: Long, start: ULong) = Variable(
        listOf(AddressRange(start, start + 0x80UL)),
        listOf(DWARFOperationsList(listOf(DWARFOperation.RegisterOffset(10U, offset, "")), AddressRange(start, start + 0x80UL))),
        "y",
        u64Id
    )
}
