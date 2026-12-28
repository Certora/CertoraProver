package wasm.host.soroban

import analysis.CommandWithRequiredDecls.Companion.mergeMany
import datastructures.stdcollections.*
import tac.generation.*
import vc.data.*

/** Rule-local observation of successful host requests, in execution order.
 * Keep the original Vals so rules can inspect nested arguments with host getters.
 */
internal class HostTrace(count: TACKeyword, vararg fields: TACKeyword) {
    private val size = count.toVar()
    private val columns = fields.map { it.toVar() }

    fun init() = mergeMany(
        assign(size) { 0.asTACExpr },
        mergeMany(columns.map { assignHavoc(it) })
    )

    fun append(vararg values: TACSymbol?) = append(values.toList())

    fun append(values: List<TACSymbol?>) = mergeMany(
        mergeMany(columns.zip(values.also { check(it.size == columns.size) }) { column, value ->
            assign(column) { Store(column.asSym(), listOf(size.asSym()), value?.asSym() ?: Val.VOID) }
        }),
        assign(size) { size.asSym() add 1.asTACExpr }
    )

    fun count(dest: TACSymbol.Var) = assign(dest) { size.asSym() }

    fun get(dest: TACSymbol.Var, index: TACSymbol, column: Int) = mergeMany(
        Trap.assert("host trace index out of range", mode = TrapMode.ASSERT) {
            index.asSym() lt size.asSym()
        },
        assign(dest) { select(columns[column].asSym(), index.asSym()) }
    )

    companion object {
        val auth = HostTrace(TACKeyword.SOROBAN_AUTH_COUNT, TACKeyword.SOROBAN_AUTH_PRINCIPAL, TACKeyword.SOROBAN_AUTH_SCOPE)
        val events = HostTrace(TACKeyword.SOROBAN_EVENT_COUNT, TACKeyword.SOROBAN_EVENT_TOPICS, TACKeyword.SOROBAN_EVENT_DATA)
        val calls = HostTrace(TACKeyword.SOROBAN_CALL_COUNT, TACKeyword.SOROBAN_CALL_TARGET,
            TACKeyword.SOROBAN_CALL_FUNCTION, TACKeyword.SOROBAN_CALL_ARGS, TACKeyword.SOROBAN_CALL_TRY)
        val upgrades = HostTrace(TACKeyword.SOROBAN_UPGRADE_COUNT, TACKeyword.SOROBAN_UPGRADE_HASH)
        val expectedError = TACKeyword.SOROBAN_EXPECT_ERROR.toVar()
    }
}
