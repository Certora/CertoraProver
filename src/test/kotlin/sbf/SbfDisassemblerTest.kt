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

package sbf

import sbf.cfg.*
import sbf.disassembler.*
import net.fornwall.jelf.ElfFile
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class SbfDisassemblerTest {

    val elf = DefaultElfFileView

    private fun convert(bytes: List<Byte>, isLSB: Boolean = true): Long {
        check(bytes.size == 8)
        val value = if (isLSB) {
            bytes.reversed() // convert to little-endian
        } else {
            bytes
        }.fold(0L) { acc, b ->
                (acc shl 8) or (b.toLong() and 0xFF)
        }
        return value
    }

    @Test
    fun test01() {
        // 0f 21 00 00 00 00 00 00
        // r1 += r2

        val bytes = listOf(
            0x0f.toByte(),
            0x21.toByte(),
            0x00.toByte(),
            0x00.toByte(),
            0x00.toByte(),
            0x00.toByte(),
            0x00.toByte(),
            0x00.toByte()
        )

        val inst1 = makeAluInst(SbfBytecode.decodeInstruction(convert(bytes, true), true, 0), elf)
        val inst2 = makeAluInst(SbfBytecode.decodeInstruction(convert(bytes, false), false, 0), elf)
        println("$inst1 and $inst2")
        Assertions.assertEquals(true, inst1.toString() == inst2.toString())
    }

    @Test
    fun test02() {
        // b7 02 00 00 f9 ff 03 00
        // r2 = 262137

        val bytes = listOf(
            0xb7.toByte(),
            0x02.toByte(),
            0x00.toByte(),
            0x00.toByte(),
            0xf9.toByte(),
            0xff.toByte(),
            0x03.toByte(),
            0x00.toByte()
        )

        val inst1 = makeAluInst(SbfBytecode.decodeInstruction(convert(bytes, true) , true, 0),elf)
        val inst2 = makeAluInst(SbfBytecode.decodeInstruction(convert(bytes, false), false, 0), elf)
        println("$inst1 and $inst2")
        Assertions.assertEquals(true, inst1.toString() == inst2.toString())
        Assertions.assertEquals(true,
        inst1 is SbfInstruction.Bin &&
            inst1.dst.r == SbfRegister.R2 &&
            (inst1.v is Value.Imm &&  (inst1.v as Value.Imm).v ==  262137UL))
    }

    @Test
    fun test03() {
        // 18 02 00 00 f8 ff ff ff    00 00 00 00 fc ff ff ff
        // r2 = -12884901896 ll
        val x = convert(listOf(
            0x18.toByte(),
            0x02.toByte(),
            0x00.toByte(),
            0x00.toByte(),
            0xf8.toByte(),
            0xff.toByte(),
            0xff.toByte(),
            0xff.toByte())
        )
        val y = convert(listOf(
            0x00.toByte(),
            0x00.toByte(),
            0x00.toByte(),
            0x00.toByte(),
            0xfc.toByte(),
            0xff.toByte(),
            0xff.toByte(),
            0xff.toByte())
        )
        val bc1 = SbfBytecode.decodeInstruction(x, true, 0)
        val bc2 = SbfBytecode.decodeInstruction(y, true, 0)
        val inst = makeLddw(bc1, listOf(bc1,bc2), 0)
        println("$inst")
        Assertions.assertEquals(true,
            inst is SbfInstruction.Bin &&
                inst.dst.r == SbfRegister.R2 &&
                (inst.v is Value.Imm &&  (inst.v as Value.Imm).v == (-12884901896).toULong()))
    }

    @Test
    fun test04() {
        // 7a 09 10 00 ff ff ff ff
        // *(u64 *) (r9 + 16) := -0x1
        val x = convert(listOf(
            0x7a.toByte(),
            0x09.toByte(),
            0x10.toByte(),
            0x00.toByte(),
            0xff.toByte(),
            0xff.toByte(),
            0xff.toByte(),
            0xff.toByte())
        )

        val bc = SbfBytecode.decodeInstruction(x, true, 0)

        val inst = makeMemInst(bc)
        println("$inst")

        Assertions.assertEquals(true,
            inst is SbfInstruction.Mem &&
                   !inst.isLoad &&
                   inst.access.base.r == SbfRegister.R9 &&
                   inst.value == Value.Imm((-1).toULong()))
    }

    @Test
    fun test05() {
        //  7b 1a b8 ff 00 00 00 00
        // *(u64 *) (r10 - 48) := r1
        val x = convert(listOf(
            0x7b.toByte(),
            0x1a.toByte(),
            0xb8.toByte(),
            0xff.toByte(),
            0x00.toByte(),
            0x00.toByte(),
            0x00.toByte(),
            0x00.toByte())
        )

        val bc = SbfBytecode.decodeInstruction(x, true, 0)

        val inst = makeMemInst(bc)
        println("$inst")

        Assertions.assertEquals(true,
            inst is SbfInstruction.Mem &&
                !inst.isLoad &&
                inst.access.base.r == SbfRegister.R10 &&
                inst.access.offset.toInt() == -72 &&
                inst.value == Value.Reg(SbfRegister.R1))
    }

    @Test
    fun `elf constant loads are zero extended`() {
        val payload = byteArrayOf(
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
            0x00, 0x80.toByte(), 0x00, 0x00
        )
        val file = Files.createTempFile("rodata", ".so").toFile()
        try {
            file.writeBytes(elf64WithRodata(payload))
            file.inputStream().use { input ->
                val reader = ElfFile.from(input)
                val view = ElfFileView(reader, ElfParser(file, reader))
                Assertions.assertEquals(0xFFL, view.getAsConstantNum(64, 1))
                Assertions.assertEquals(0xFFFFL, view.getAsConstantNum(64, 2))
                Assertions.assertEquals(0xFFFFFFFFL, view.getAsConstantNum(64, 4))
                Assertions.assertEquals(0x8000L, view.getAsConstantNum(68, 2))
                Assertions.assertEquals(true, view.isReadOnlyGlobalVariable(64, 2))
            }
        } finally {
            file.delete()
        }
    }

    /**
     * ELF64 whose file offsets equal virtual addresses, because [ElfFileView.getAsConstantNum] seeks to the address.
     * `.rodata` holds [payload] at address 64.
     */
    private fun elf64WithRodata(payload: ByteArray): ByteArray {
        check(payload.size == 8)
        val shstr = "\u0000.rodata\u0000.shstrtab\u0000".toByteArray(StandardCharsets.US_ASCII)
        val buf = ByteBuffer.allocate(288).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0x7f.toByte())
        buf.put("ELF".toByteArray(StandardCharsets.US_ASCII))
        buf.put(2.toByte()) // ELFCLASS64
        buf.put(1.toByte()) // ELFDATA2LSB
        buf.put(1.toByte()) // version
        buf.position(16)
        buf.putShort(3) // ET_DYN
        buf.putShort(247) // EM_BPF
        buf.putInt(1)
        buf.position(40)
        buf.putLong(96) // e_shoff
        buf.position(52)
        buf.putShort(64) // e_ehsize
        buf.position(58)
        buf.putShort(64) // e_shentsize
        buf.putShort(3) // e_shnum
        buf.putShort(2) // e_shstrndx
        buf.position(64)
        buf.put(payload)
        buf.position(72)
        buf.put(shstr)
        buf.position(160) // section 1, .rodata
        buf.putInt(1) // sh_name
        buf.putInt(1) // SHT_PROGBITS
        buf.putLong(2) // SHF_ALLOC
        buf.putLong(64) // sh_addr
        buf.putLong(64) // sh_offset
        buf.putLong(payload.size.toLong())
        buf.putInt(0)
        buf.putInt(0)
        buf.putLong(1) // sh_addralign
        buf.putLong(0)
        buf.putInt(9) // section 2, .shstrtab
        buf.putInt(3) // SHT_STRTAB
        buf.putLong(0)
        buf.putLong(0)
        buf.putLong(72)
        buf.putLong(shstr.size.toLong())
        buf.putInt(0)
        buf.putInt(0)
        buf.putLong(1)
        buf.putLong(0)
        return buf.array()
    }
}
