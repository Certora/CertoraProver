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

package bridge

import kotlinx.serialization.Serializable
import spec.CVLWarningLogger
import tac.TACStorageLayout
import tac.TACStorageSlot
import datastructures.stdcollections.*

@RequiresOptIn
annotation class StorageTestOnly

/**
 * This provides a representation for the JSON format produced by solc for the storageLayout of a contract
 * @types nullable because sometimes input to this will be null (if there are no variables in storage)
 */
@Serializable
data class StorageLayout(val storage: List<StorageSlot>, @property:StorageTestOnly val types: Map<String, SolcType>?, val storageHashArgsReversed: Boolean = false) {
    constructor() : this(listOf(), null)

    /**
     * Keys the slots by label. A label shared by several slots (e.g., a contract redeclaring a private variable of a
     * base contract) is suffixed with the slot, and the offset if it's nonzero: `_name@3`, `_x@5:8`. Keying them all
     * by the bare label would keep only one of them, and the storage analysis would then have no type for the
     * others. These keys are not identifiers, so CVL can't refer to them; it couldn't anyway, as the symbol table
     * drops duplicate labels.
     */
    @OptIn(StorageTestOnly::class)
    fun toTACStorageLayout(): TACStorageLayout {
        val duplicateLabels = storage.groupingBy { it.label }.eachCount().filterValues { it > 1 }.keys
        return TACStorageLayout(storageHashArgsReversed, storage.associate { slot ->
            if (slot.descriptor == null) {
                CVLWarningLogger.generalWarning(
                    "no type description for slot: $slot"
                )
            }
            val key = when {
                slot.label !in duplicateLabels -> slot.label
                slot.offset == 0 -> "${slot.label}@${slot.slot}"
                else -> "${slot.label}@${slot.slot}:${slot.offset}"
            }
            key to TACStorageSlot(slot, types)
        })
    }
}
