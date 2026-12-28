package wasm.host.soroban

import analysis.CommandWithRequiredDecls.Companion.mergeMany
import datastructures.stdcollections.*
import tac.Tag
import tac.generation.*
import vc.data.*
import wasm.host.soroban.types.*
import java.math.BigInteger

/** Replay a straight-line sequence of mandatory SEP-41 transfers.
 * This summary is opt-in: arbitrary calls retain their unconstrained results.
 * The first failed transfer aborts the journal, including earlier assets.
 */
internal object TokenJournal {
    private val base = TACKeyword.SOROBAN_TOKEN_BASE.toVar()
    private val work = TACKeyword.SOROBAN_TOKEN_WORK.toVar()
    private val next = TACKeyword.SOROBAN_TOKEN_NEXT.toVar()
    private val aborted = TACKeyword.SOROBAN_TOKEN_FAILED.toVar()
    private val limit = BigInteger.TWO.pow(127).asTACExpr
    private val transfer = checkNotNull(SymbolType.bytesAsSymbolSmall("transfer".map { it.code.toUByte() }))

    fun init() = mergeMany(
        defineMap(base) { 0.asTACExpr },
        assign(work) { base.asSym() },
        assign(next) { 0.asTACExpr },
        assign(aborted) { false.asTACExpr }
    )

    fun fund(asset: TACSymbol, owner: TACSymbol, amount: TACSymbol) = mergeMany(
        Trap.assert("invalid initial token balance", mode = TrapMode.ASSERT) {
            (next.asSym() eq 0.asTACExpr) and (amount.asSym() lt limit)
        },
        assign(base) {
            Store(base.asSym(), listOf(Val.digest(asset.asSym()), Val.digest(owner.asSym())), amount.asSym())
        },
        assign(work) { base.asSym() }
    )

    private fun complete() = Trap.assert("unprocessed token calls", mode = TrapMode.ASSERT) {
        next.asSym() eq TACKeyword.SOROBAN_CALL_COUNT.toVar().asSym()
    }

    fun failed(dest: TACSymbol.Var) = mergeMany(complete(), assign(dest) { aborted.asSym() })

    fun balance(dest: TACSymbol.Var, asset: TACSymbol, owner: TACSymbol) = mergeMany(
        complete(),
        assign(dest) {
            val token = Val.digest(asset.asSym())
            val account = Val.digest(owner.asSym())
            ite(aborted.asSym(), select(base.asSym(), token, account), select(work.asSym(), token, account))
        }
    )

    fun step(): analysis.CommandWithRequiredDecls<TACCmd.Simple> {
        val asset = TACKeyword.TMP(Tag.Bit256)
        val method = TACKeyword.TMP(Tag.Bit256)
        val args = TACKeyword.TMP(Tag.Bit256)
        val optional = TACKeyword.TMP(Tag.Bit256)
        val amount = TACKeyword.TMP(Tag.Bit256)
        val from = VecType.getValue(args, 0.asTACExpr)
        val to = VecType.getValue(args, 1.asTACExpr)
        val value = VecType.getValue(args, 2.asTACExpr)
        val token = Val.digest(asset.asSym())
        val seller = Val.digest(from)
        val buyer = Val.digest(to)
        return mergeMany(
            HostTrace.calls.get(asset, next, 0),
            HostTrace.calls.get(method, next, 1),
            HostTrace.calls.get(args, next, 2),
            HostTrace.calls.get(optional, next, 3),
            Trap.assert("expected mandatory transfer(Address,Address,i128)", mode = TrapMode.ASSERT) {
                (method.asSym() eq transfer.asSym()) and (optional.asSym() eq 0.asTACExpr) and
                    (select(VecType.sizes.asSym(), args.asSym()) eq 3.asTACExpr) and
                    Val.hasTag(from, Val.Tag.AddressObject) and Val.hasTag(to, Val.Tag.AddressObject) and
                    (Val.hasTag(value, Val.Tag.I128Small) or Val.hasTag(value, Val.Tag.I128Object))
            },
            IntType.I128.decodeVal(amount, value),
            assign(aborted) {
                val debit = select(work.asSym(), token, seller)
                val credit = select(work.asSym(), token, buyer)
                aborted.asSym() or (debit lt amount.asSym()) or
                    ((seller neq buyer) and ((credit add amount.asSym()) ge limit))
            },
            assign(work) {
                val debit = select(work.asSym(), token, seller)
                Store(work.asSym(), listOf(token, seller), debit sub amount.asSym())
            },
            assign(work) {
                val credit = select(work.asSym(), token, buyer)
                Store(work.asSym(), listOf(token, buyer), credit add amount.asSym())
            },
            assign(next) { next.asSym() add 1.asTACExpr }
        )
    }
}
