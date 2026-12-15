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
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package sbf.dwarf

import analysis.worklist.StepResult
import analysis.worklist.VisitingWorklistIteration
import config.Config
import config.DebugAdapterProtocolMode
import config.DestructiveOptimizationsModeEnum
import config.keepsNamingAnnotations
import datastructures.stdcollections.*
import dwarf.*
import kotlinx.serialization.Serializable
import log.*
import report.checkWarn
import sbf.cfg.*
import sbf.disassembler.Label
import sbf.disassembler.SbfRegister
import utils.*
import vc.data.CoreTACProgram
import vc.data.SnippetCmd
import vc.data.TACMeta
import java.nio.file.Paths

val logger = Logger(LoggerTypes.SBF_DEBUG_ANNOTATOR)

private typealias CallStack = List<CallStackLevel>
private typealias InsPtr = Pair<Label, Int>


/**
 * This class is responsible for generating [DWARFCfgEdgeLabel] into the [MutableSbfCFG].
 *
 * A [DWARFCfgEdgeLabel] either represents start and end of functions (and hereby allow reconstructing the call stack)
 * or it represents relevant information for variables. I.e. where a store into or a load from a source code variable occurs.
 *
 * How it works:
 *
 * DWARF debug information contains tree formed of Debugging Information Entries (DIEs).
 *
 * The level in which the DIE occurs in the three matches the inlining depth. Example: If there is a method
 * foo(){
 *    bar()
 * }
 *
 * bar(){
 *    baz()
 *    bax()
 * }
 * where foo is a subprogram (or subroutine) and all methods bar, baz, bax are fully inlined, then the DWARF tree
 * represents:
 *
 * foo
 * |-- bar
 *     |-- baz
 *     |-- bax
 *
 * The algorithm traverses each edge of the CFG with once and for each edge [currIns / currAddr] -> [succIns / succAddrs],
 * and it computes the delta between the tree at currIns and at succIns.
 *
 * For the call stack:
 * Hereby, the delta is composed by pop [DWARFCfgEdgeLabel.ScopeStart] and push operations [DWARFCfgEdgeLabel.ScopeEnd].
 * These scopes create the call stack. For the construction [getEdgeAnnotationsWhenAddressChanges].
 *
 * Then the variables are added at each [CallStackLevel].
 *
 * For the variables:
 * When each statement is visited, a check is performed if either [currAddr] -> [succAddr] makes a variable live, that is
 * the debug information (a DIE node with DW_TAG_variable or DW_TAG_formal) states that [currAddr] is not in variable's range, but [succAddr].
 * Additionally, for the instruction [SbfInstruction.Bin] and [SbfInstruction.Mem] that use variables, there is a check performed whether
 * a variable that is live (according to DWARF at [currAddr]) stores or loads a register used at the instruction. If that's the case
 * ta [DWARFCfgEdgeLabel.VariableOffsetAccess] is added (with the respective offset in case of a mem load or store).
 *
 * For details see [getEdgeAnnotationsAddressRemainsUnchanged] and [getEdgeAnnotationsWhenAddressChanges]
 *
 * Eventually, after computing the edge labels, the algorithm inserts [SbfInstruction.Debug] statement with [MetaData].
 * Note, that this algorithm also inserts additional blocks as of [SbfInstruction.Jump] instruction with two targets
 * where the information along any of the two targets might differ (i.e. a scope could be closed along one edge but wasn't along the other).
 * See [mutateInterCfg] and [mutateInterCfg].
 */

private const val ALIGNMENT = 8
/** Larger variables do not locate the frame base: their type may be that of what they point to. */
private const val MAX_SIZE_FOR_FRAME_BASE = 16L
/** SBF frames are a multiple of this many bytes. */
private const val FRAME_SIZE_UNIT = 4096L
/** The bottom of a frame that passes arguments past the fifth to its calls holds them in at most this many bytes. */
private const val OUTGOING_ARGUMENTS_AREA = 256L

class DWARFEdgeLabelAnnotator(
    private val debugInformation: DebugSymbols,
    private val debugNodeOfSubProgram: Subprogram,
    private val input: MutableSbfCFG,
    private val entryAddr: ULong
) {
    private val scopes: MutableMap<ULong, MutableSet<DwarfMethod>> = mutableMapOf()
    private val insToAddr: MutableMap<SbfInstruction, ULong> = mutableMapOf()
    private val callStackCache = mutableMapOf<ULong, CallStack>()

    /** See [estimateFrameBase]. */
    private val frameBasePointerOffset: Long? by lazy {
        val accesses = input.getBlocks().values.flatMap { b ->
            b.getInstructions().filterIsInstance<SbfInstruction.Mem>()
                .filter { it.access.base == STACK_REG }
                .map { it.access.offset.toLong() }
        }
        // the stack store right before each instruction's address, if any
        val storeBefore = input.getBlocks().values.flatMap { b ->
            b.getInstructions().zipWithNext().mapNotNull { (prev, inst) ->
                val store = (prev as? SbfInstruction.Mem)?.takeIf { !it.isLoad && it.access.base == STACK_REG }
                    ?: return@mapNotNull null
                insToAddr[inst]?.let { it to (store.access.offset.toLong() to store.access.width.toInt()) }
            }
        }.toMap()
        val methods = listOf<DwarfMethod>(debugNodeOfSubProgram) + debugNodeOfSubProgram.inlined_methods
        estimateFrameBase(accesses, storeBefore::get, methods.flatMap { it.getVars() }, input.passesStackArguments())
    }

    private fun getCallStackAtLocationSortedByDepth(curr: ULong): CallStack {
        return callStackCache.getOrPut(curr) {
            val res = mutableListOf<CallStackLevel>()
            scopes.values.forEach { e ->
                val filtered = e.filterToSet { it.isInRanges(curr) }
                if (filtered.isNotEmpty()) {
                    res.add(CallStackLevel.create(filtered, this.frameBasePointerOffset))
                }
            }
            res.add(CallStackLevel.create(setOf(debugNodeOfSubProgram), this.frameBasePointerOffset))
            res.sortedBy { it.level }
        }.also {
            check(it.isNotEmpty()) { "Call stack is empty" }
        }
    }

    data class WorklistElement(val currInsPtr: InsPtr, val lastSeenAddr: ULong, val nextInsPtr: InsPtr) {
        init {
            check(nextInsPtr.second == 0 ||
                (currInsPtr.first == nextInsPtr.first && (currInsPtr.second + 1 == nextInsPtr.second))
            ) {
                "Expecting successor to be either in the same basic block and the nextIns ptr must be " +
                    "or the are in different block and the next instruction must be a first instruction of the basic block."
            }
        }
    }

    private fun CallStack.getTopEl(): CallStackLevel {
        return last()
    }

    fun addDebugInformation() {
        val start = System.currentTimeMillis()
        if (Config.CallTraceDebugAdapterProtocol.get() == DebugAdapterProtocolMode.DISABLED) {
            return
        }
        if (!debugNodeOfSubProgram.getDeclRange().isInSources()) {
            return
        }
        computeScopes()
        logger.debug { "Computed scopes for ${debugNodeOfSubProgram.getMethodName()} (total scopes: ${scopes.values.sumOf { it.size }})" }
        logger.debug { "Scopes levels: ${scopes.mapValues { it.value.size }}" }
        computeAddressesPerInstruction()
        logger.debug { "Computed addresses for all instructions of ${debugNodeOfSubProgram.getMethodName()}" }
        annotateCFGBlocks()
        logger.debug { "Computed intra-procedural debug information for ${debugNodeOfSubProgram.getMethodName()} (number of blocks: ${input.getMutableBlocks().values.size}, totalInstructions: ${input.getMutableBlocks().values.sumOf { it.getInstructions().size }})" }
        annotateCFGEdges()
        if (Config.CallTraceDebugAdapterProtocol.get() == DebugAdapterProtocolMode.VARIABLES) {
            DebugRegisterProvenance.record(input)
        }
        val end = System.currentTimeMillis()
        logger.debug { "Computed inter-procedural debug information for ${debugNodeOfSubProgram.getMethodName()} (inter-block-edges: ${input.getMutableBlocks().values.sumOf { it.getMutableSuccs().size }})" }
        TOTAL_ANNOTATOR_TIME += (end - start)
        logger.info { "Enriched CFG with debug information in ${(end - start) / 1000}s\" / total-time: ${TOTAL_ANNOTATOR_TIME / 1000}s for ${debugNodeOfSubProgram.getMethodName()}" }
        input.verify(false, "after annotating cfg with debug information")
    }

    /** A new block holding [annotations] that jumps to [redirectedLabel]; none when [emitsOnlyNames] and there is nothing to hold. */
    private fun insertNewBasicBlockWithTarget(annotations: List<DWARFCfgEdgeLabel>, redirectedLabel: Label): MutableSbfBasicBlock? {
        if (emitsOnlyNames() && annotations.isEmpty()) {
            return null
        }
        val newBlockLabel = input.freshLabel()
        val newBlock = input.getOrInsertBlock(newBlockLabel)
        newBlock.add(annotations.toDwarfInstruction())
        newBlock.add(SbfInstruction.Jump.UnconditionalJump(redirectedLabel))
        return newBlock
    }

    private fun annotateCFGEdges() {

        val cfgEdgeToAnnotation = input.getBlocks().map { currEntry ->
            val currBB = currEntry.value
            val lastCurrIns = currBB.getInstructions().last()
            val labelToAnnotations = currBB.getSuccs().map { succBB ->
                val firstInsSucc = succBB.getInstruction(0)
                succBB.getLabel() to getEdges(lastCurrIns, firstInsSucc)
            }
            currBB.getLabel() to labelToAnnotations
        }

        cfgEdgeToAnnotation.forEach {
            val currBBLabel = it.first
            val currBB = input.getMutableBlock(currBBLabel)
            val lastCurrIns = currBB!!.getInstructions().last()
            val labelToAnnotations = it.second
            when (labelToAnnotations.size) {
                0 -> {
                    //Handling end of control flow.
                    val currStack = getCallStackAtLocationSortedByDepth(insToAddr[lastCurrIns]!!)
                    val toPopEndOfControlFlow = currStack.map { it.toFunctionEnd() }.emitted()
                    if (!emitsOnlyNames() || toPopEndOfControlFlow.isNotEmpty()) {
                        currBB.add(currBB.getInstructions().lastIndex, toPopEndOfControlFlow.toDwarfInstruction())
                    }
                }

                1 -> {
                    require(lastCurrIns is SbfInstruction.Jump.UnconditionalJump || lastCurrIns is SbfInstruction.Jump.ConditionalJump)
                    val targetAndAnnotation = labelToAnnotations.first()
                    val target = targetAndAnnotation.first
                    val newBlock = insertNewBasicBlockWithTarget(targetAndAnnotation.second, target)
                        ?: return@forEach
                    val newIns = when (lastCurrIns) {
                        is SbfInstruction.Jump.ConditionalJump -> {
                            check(lastCurrIns.falseTarget == null)
                            SbfInstruction.Jump.ConditionalJump(lastCurrIns.cond, newBlock.getLabel(), null, lastCurrIns.metaData)
                        }

                        is SbfInstruction.Jump.UnconditionalJump -> SbfInstruction.Jump.UnconditionalJump(newBlock.getLabel(), lastCurrIns.metaData)
                        else -> error("The structure of the CFG is broken, expecting a successor only when we have a conditional jump or an unconditional jump. Found $lastCurrIns")
                    }
                    val targetBlock = input.getMutableBlock(target)!!
                    currBB.removeSucc(targetBlock)
                    currBB.addSucc(newBlock)
                    newBlock.addSucc(targetBlock)

                    currBB.replaceInstruction(currBB.numOfInstructions() - 1, newIns)
                }

                2 -> {
                    require(lastCurrIns is SbfInstruction.Jump.ConditionalJump)

                    val target1 = labelToAnnotations[0]
                    val target2 = labelToAnnotations[1]
                    val oldTargetBlock1Label = lastCurrIns.target
                    val oldTargetBlock2Label = lastCurrIns.falseTarget ?: error("Expecting to have a false target.")

                    check(oldTargetBlock1Label == target1.first)
                    check(oldTargetBlock2Label == target2.first)
                    val oldTarget1 = input.getMutableBlock(oldTargetBlock1Label)!!
                    val oldTarget2 = input.getMutableBlock(oldTargetBlock2Label)!!

                    val newTarget1Block = insertNewBasicBlockWithTarget(target1.second, oldTargetBlock1Label)
                    val newTarget2Block = insertNewBasicBlockWithTarget(target2.second, oldTargetBlock2Label)
                    if (newTarget1Block == null && newTarget2Block == null) {
                        return@forEach
                    }
                    val succ1 = newTarget1Block ?: oldTarget1
                    val succ2 = newTarget2Block ?: oldTarget2

                    val newIns = SbfInstruction.Jump.ConditionalJump(lastCurrIns.cond, succ1.getLabel(), succ2.getLabel(), lastCurrIns.metaData)

                    currBB.removeSucc(oldTarget1)
                    currBB.removeSucc(oldTarget2)

                    currBB.addSucc(succ1)
                    currBB.addSucc(succ2)

                    newTarget1Block?.addSucc(oldTarget1)
                    newTarget2Block?.addSucc(oldTarget2)

                    currBB.replaceInstruction(currBB.numOfInstructions() - 1, newIns)
                }

                else -> error("Expecting at most two successors per block, found ${labelToAnnotations.size}")
            }

        }

        val intialCallStack = getCallStackAtLocationSortedByDepth(entryAddr)
        checkWarn(intialCallStack.all { it.scopes.size == 1 }) { "Expecting opening call stack at beginning of method to only have one opening at any level " }
        val openingAnnotations = (intialCallStack.flatMap { it.toStartLabels(input.getMutableEntry().getInstruction(0), entryAddr, entryAddr) } + listOfNotNull(getExplicitDebugStep(entryAddr))).emitted()
        if (openingAnnotations.isNotEmpty()) {
            input.getMutableEntry().add(0, openingAnnotations.toDwarfInstruction())
        }
    }

    private fun getEdges(current: SbfInstruction, successor: SbfInstruction): List<DWARFCfgEdgeLabel> {
        val currAddr = insToAddr[current]!!
        val succAddr = insToAddr[successor]!!
        return if (succAddr == currAddr) {
            getEdgeAnnotationsAddressRemainsUnchanged(current, currAddr)
        } else {
            getEdgeAnnotationsWhenAddressChanges(current, currAddr, succAddr)
        }.also { check(it.toSet().size == it.size){ "There is duplicated information in the labels $it"} }
            .emitted()
    }

    private fun annotateCFGBlocks() {
        input.getMutableBlocks().forEachEntry { entry ->
            val bb = entry.value
            val instructions = bb.getLocatedInstructions()
            check(instructions.dropLast(1).all { (it.inst !is SbfInstruction.Jump.ConditionalJump && it.inst !is SbfInstruction.Jump.UnconditionalJump) }) { "Expecting to see a jump instruction only as last statement of the block " }
            val toInsert = instructions.drop(1).fold(listOf<Pair<LocatedSbfInstruction, List<DWARFCfgEdgeLabel>>>(instructions[0] to emptyList())) { acc, curr ->
                val last = acc.last().first
                val annotations = getEdges(last.inst, curr.inst)
                acc + (curr to annotations)
            }.filter { it.second.isNotEmpty() }
            toInsert.reversed().forEach {
                bb.add(it.first.pos, it.second.toDwarfInstruction())
            }
        }
    }

    /**
     * Fills the [insToAddr] map so that every instruction has a unique address from the preceeding commands.
     */
    private fun computeAddressesPerInstruction() {
        val entryBlock = input.getMutableEntry()
        val entryIns = (entryBlock.getLabel() to 0)
        insToAddr[entryIns.getInstruction()] = entryAddr
        val seeds = entryIns.getSuccessorInstructions().map { succ -> WorklistElement(entryIns, entryAddr, succ) }
        object : VisitingWorklistIteration<WorklistElement, Unit, Boolean>() {
            override fun process(it: WorklistElement): StepResult<WorklistElement, Unit, Boolean> {
                check(it.nextInsPtr != it.currInsPtr) { "There shouldn't be any self-egdes" }

                val nextWorklistElements = mutableSetOf<WorklistElement>()
                val currInsPtr = it.nextInsPtr
                val succAddr = currInsPtr.getInstruction().getAddress() ?: it.lastSeenAddr
                check(insToAddr[currInsPtr.getInstruction()] == null || insToAddr[currInsPtr.getInstruction()] == succAddr) { "Expecting a unique address per statement, but found $succAddr and ${insToAddr[currInsPtr.getInstruction()]} for command ${currInsPtr}." }
                insToAddr[currInsPtr.getInstruction()] = succAddr
                val succsInstructions = currInsPtr.getSuccessorInstructions()
                succsInstructions.forEach { succInsPtr ->
                    nextWorklistElements.add(WorklistElement(currInsPtr, succAddr, succInsPtr))
                }
                return this.cont(nextWorklistElements)
            }

            override fun reduce(results: List<Unit>): Boolean {
                return true
            }

        }.submit(seeds)
    }

    private fun computeScopes() {
        debugNodeOfSubProgram.inlined_methods.forEach { inlinedMethod ->
            val relevantNode = !Config.CallTraceDebugAdapterProtocolOnlyInSources.get() || inlinedMethod.getRange().isInSources() || inlinedMethod.getDeclRange().isInSources()
            if (relevantNode) {
                scopes.getOrPut(inlinedMethod.getDepth()) { mutableSetOf() }
                    .add(inlinedMethod)
            }
        }
    }

    private fun getEdgeAnnotationsAddressRemainsUnchanged(currInsPtr: SbfInstruction, currAddr: ULong): List<DWARFCfgEdgeLabel> {
        val currStack = getCallStackAtLocationSortedByDepth(currAddr)
        return currStack.getTopEl().handleDirectMemoryAccess(currInsPtr, currAddr).toList()
    }

    private fun getEdgeAnnotationsWhenAddressChanges(currIns: SbfInstruction, currAddr: ULong, succAddr: ULong): List<DWARFCfgEdgeLabel> {
        check(succAddr != currAddr) { "Expecting to have two different addresses for currAddr and succAddr." }
        val currStack = getCallStackAtLocationSortedByDepth(currAddr)
        val succStack = getCallStackAtLocationSortedByDepth(succAddr)

        val commonSharedStack = currStack.zip(succStack)
            .takeWhile { it.first == it.second }
            .map { it.first }

        /**
         *  Close (pop) the call stacks on the current stack that are not in the shared stack.
         *  In revered order so that top most calls are closed first.
         */
        val toPop = currStack.drop(commonSharedStack.size).reversed()
            .map { callStackLevel ->
                callStackLevel.toEndLabels(currIns, currAddr, succAddr)
            }
        val variableInformationOnTop = commonSharedStack.getTopEl().handleVariablesOnStep(currIns, currAddr, succAddr)

        /**
         *  Open (push) the call stacks of the successor stack that are not in the shared stack
         */
        val toPush = succStack.drop(commonSharedStack.size)
            .map { callStackLevel ->
                callStackLevel.toStartLabels(currIns, currAddr, succAddr)
            }

        val nonePersistentStackChanges = getNonePersistentStackChanges(commonSharedStack, currIns, currAddr, succAddr)
        val currDebugStep = getExplicitDebugStep(currAddr)
        val succDebugStep = getExplicitDebugStep(succAddr)
        val explicitDebugStep = if (succDebugStep != null && currDebugStep != succDebugStep) {
            listOf(succDebugStep)
        } else {
            listOf()
        }

        return toPop.flatten() +
            variableInformationOnTop +
            nonePersistentStackChanges +
            toPush.flatten() +
            explicitDebugStep
    }

    /**
     * Handles the case that variables become live on a lower level of the call stack,
     * when [handleVariablesOnStep] is not empty, it means that on a lower level of the stack
     * some variable became live when stepping from [currAddr] to [succAddr]. To not miss this
     * variable becoming live, iterate also over the [commonSharedStack].
     *
     * Note that some of the stack changes are _persistent_ and others not.
     * This
     */
    private fun getNonePersistentStackChanges(commonSharedStack: List<CallStackLevel>, currIns: SbfInstruction, currAddr: ULong, succAddr: ULong): List<DWARFCfgEdgeLabel> {
        if (Config.CallTraceDebugAdapterProtocol.get() != DebugAdapterProtocolMode.VARIABLES) {
            return listOf()
        }

        val toPopAndVariableLabels = mutableListOf<DWARFCfgEdgeLabel>()
        val potentiallyPoppedStack = mutableListOf<CallStackLevel>()

        /**
         * keeps track of the lowest index at which variable changes occurred, so that
         * we can push the popped stack elements back onto the stack.
         */
        var lastSeenIdx = 0
        /**
         * Iterates over the common shared stack in reversed order (from top of the stack to bottom).
         * For every element except the top stack, check if the statements introduces variable information.
         * If yes, first close/pop the stacks that we've already seen (tracked in [potentiallyPoppedStack]),
         * and then add the actual variable changes, clear the temporary results in [potentiallyPoppedStack]
         * and proceed.
         *
         * Always add the callstack to potentiallyPoppedStack, also in case of the topmost element,
         * as this may also be needed to be popped.
         */
        commonSharedStack.reversed().forEachIndexed { idx, callStackLevel ->
            if (commonSharedStack.getTopEl() != callStackLevel) {
                val variableChange = callStackLevel.handleVariablesOnStep(currIns, currAddr, succAddr)
                if (variableChange.isNotEmpty()) {
                    toPopAndVariableLabels.addAll((potentiallyPoppedStack.map { it.toFunctionEnd() } + variableChange))
                    potentiallyPoppedStack.clear()
                    lastSeenIdx = idx
                }
            }

            potentiallyPoppedStack.add(callStackLevel)
        }
        /**
         * All the labels that need to be pushed back on to the stack so that the stack actually remains
         * unchanged to the user.
         * When creating the push labels, the formal parameters are excluded, as this not
         * an actual call stack push operation.
         */
        val toPushLabels = commonSharedStack.drop(commonSharedStack.size - lastSeenIdx).flatMap { it.toStartLabelsWithoutFormals() }
        return (toPopAndVariableLabels + toPushLabels).map { it.asPersistent(ALWAYS_PERSIST_PUSH_POPS_DUE_TO_VARIABLES) }
    }

    private fun getExplicitDebugStep(addr: ULong): DWARFCfgEdgeLabel.DebugStep? {
        return debugInformation.lookUpLineNumberInfo(addr)?.let {
            it.asRange()?.let { r -> DWARFCfgEdgeLabel.DebugStep(r) }
        }
    }

    fun SbfInstruction.getAddress(): ULong? = this.metaData.getVal(SbfMeta.SBF_ADDRESS)
    fun InsPtr.getInstruction(): SbfInstruction = input.getMutableBlock(this.first)!!.getInstruction(this.second)

    private fun InsPtr.getSuccessorInstructions(): List<InsPtr> {
        val insIndex = this.second
        val bb = input.getMutableBlock(this.first)!!
        if (insIndex < bb.numOfInstructions() - 1) {
            return listOf(bb.getLabel() to insIndex + 1)
        }
        return bb.getMutableSuccs().filter { it.numOfInstructions() > 0 }.map { it.getLabel() to 0 }
    }

    private fun List<DWARFCfgEdgeLabel>.toDwarfInstruction() =
        SbfInstruction.Debug(this.flatMapToSet { it.usedRegisters() }, MetaData(Pair(SbfMeta.SBF_DWARF_DEBUG_ANNOTATIONS, this)))

    companion object {
        fun printDebugAnnotatorStats(program: CoreTACProgram, msg: String) {
            if(logger.isEnabled){
                val stats = DebugAnnotatorStats()
                program.ltacStream().forEach {
                    it.cmd.maybeAnnotation(TACMeta.SNIPPET).let { snippet ->
                        when(snippet){
                            is SnippetCmd.SolanaSnippetCmd.ExplicitDebugPopAction -> stats.popAnnotations++
                            is SnippetCmd.SolanaSnippetCmd.ExplicitDebugPushAction -> stats.pushAnnotations++
                            is SnippetCmd.ExplicitDebugStep -> stats.explicitStepAnnotations++
                            is SnippetCmd.SolanaSnippetCmd.VariableBecomingLive -> stats.variableLifeAnnotations++
                            is SnippetCmd.SolanaSnippetCmd.DirectMemoryAccess -> stats.directAccessAnnotations++
                            else -> {}
                        }
                    }
                    stats.allCommands++
                }
                logger.info { msg +"\n" + stats }
            }
        }

        /**
         * This flags changes the semantics of stack push and pops.
         *
         * Say we have some instruction and the stack before and after it:
         *
         * current call stack (at address 10)
         * ---
         * foo
         * baz
         * bar
         * ---
         *
         * actual statement some variable x in bar(!) turns life / or is assigned to.
         *
         * next call stack (at address 11)
         * ---
         * goo
         * baz
         * bar
         * ---
         *
         * If the flag is false (default), the pops of foo and baz are made and the variables are updated,
         * but none persistent and the user won't see the call stack pops until bar is on top of the stack.
         * I.e. the user will see the call stack moving from
         * foo -> goo directly, (i.e. this stack movement is what the address information encodes)
         *
         * If the flag is true, foo and baz are popped, the variable update in bar is performed and goo is pushed.
         * In the debugging session this has the impact that the debugger (top of) stacks are
         * foo -> bar -> goo. (i.e. this stack movement is what the variable information encodes)
         *
         * Due to inlining, it's unclear what the original semantics of the program were, so this is an approximation.
         */
        const val ALWAYS_PERSIST_PUSH_POPS_DUE_TO_VARIABLES = false
        private var TOTAL_ANNOTATOR_TIME = 0L
    }
}

/**
 * Data class to hold a set of DWARFTreeNodes that are all on the same level in the DWARF tree.
 */
data class CallStackLevel private constructor(val scopes: Set<DwarfMethod>, val frameBasePointer: Long?) {
    val level = scopes.mapToSet { it.getDepth() }.firstOrNull() ?: error("All nodes must be on the same depth")

    init {
        check(scopes.isNotEmpty()) { "Should not have an empty list here." }
    }

    /**
     * The set of variables within the current [scopes] nodes including the variables
     * in all [DwTag.LEXICAL_BLOCK] beneath the scopes.
     */
    val variables = run {
        if (Config.CallTraceDebugAdapterProtocol.get() != DebugAdapterProtocolMode.VARIABLES) {
            setOf()
        } else {
            this.scopes.flatMapToSet { method ->
                method.getVars().flatMap { variable ->
                    if (variable.register_locations.isEmpty()) {
                        variable.address_ranges.map { r -> SourceVariableDebugInformation(variable.var_name, variable.getType(), r, listOf()) }
                    } else {
                        variable.register_locations.map { r ->
                            SourceVariableDebugInformation(variable.var_name, variable.getType(), r.range, r.operations)
                        }
                    }
                }
            }
        }
    }

    fun toFunctionEnd(): DWARFCfgEdgeLabel.ScopeEnd {
        val allMatchingPushesInSources = this.scopes.all { it.getDeclRange().isInSources() }
        return DWARFCfgEdgeLabel.ScopeEnd.FunctionEnds(level, allMatchingPushesInSources)
    }

    /**
     * Translates this call stack level to the respective start labels.
     * For each [DWARFTreeNode] in [scopes] it creates the respective edge and also adds all formal variables annotations,
     * for instance for [DwTag.FORMAL_PARAMETER].
     */
    fun toStartLabels(currIns: SbfInstruction, currAddr: ULong, succAddr: ULong): List<DWARFCfgEdgeLabel> {
        return scopes.flatMap {
            val level = create(setOf(it), this.frameBasePointer)
            listOf(it.toFunctionStart()) + (level.handleFormalParametersOnFunctionStart(succAddr) + level.handleVariablesOnStep(currIns, currAddr, succAddr)).toList()
        }
    }

    /**
     * Creates the start labels _without_ formals.
     */
    fun toStartLabelsWithoutFormals(): List<DWARFCfgEdgeLabel> {
        return scopes.flatMap { listOf(it.toFunctionStart()) }
    }

    /**
     * Translates this call stack level to the respective end annotations.
     * Note, for each level this one creates a single end annotation as we always only want to pop a level once and not multiple times.
     * This in not symmetric to [toStartLabels].
     */
    fun toEndLabels(currIns: SbfInstruction, currAddr: ULong, succAddr: ULong): List<DWARFCfgEdgeLabel> {
        return handleVariablesOnStep(currIns, currAddr, succAddr).toList() + listOf(toFunctionEnd())
    }

    /**
     * Creates all [DWARFCfgEdgeLabel] for variables that become life at a function start.
     * The small difference to [handleVariablesOnStep] here is that all variables that are in range are considered,
     * and we don't check for the [currAddr]. I.e. we consider _all variables_ as new variables, as we enter a new scope.
     */
    private fun handleFormalParametersOnFunctionStart(succAddr: ULong): Set<DWARFCfgEdgeLabel.VariableBecomingLive> {
        if (Config.CallTraceDebugAdapterProtocol.get() != DebugAdapterProtocolMode.VARIABLES) {
            return setOf()
        }
        return variables.filter { it.inRange(succAddr) }.mapToSet { el ->
            DWARFCfgEdgeLabel.VariableBecomingLive(this, el)
        }
    }

    /**
     * This method creates [DWARFCfgEdgeLabel] for two different cases:
     *
     * 1. A variable becomes life on the edge from [currAddr] to [succAddr].
     * 2. A variable is used and is currently in the range at the [succAddr], i.e. for a variable v we have v.low_pc <= succAddr < v.high_pc, (see [handleDirectMemoryAccess])
     * As "used" we currently handle either
     * a) case [SbfInstruction.Bin] where the stored register [dst] equals to the register variable from DWARF.
     * b) case [SbfInstruction.Bin] where the read register [v] is equal to the R0 register (special handling to ensure we always track the return value)
     */
    fun handleVariablesOnStep(currIns: SbfInstruction, currAddr: ULong, succAddr: ULong): Set<DWARFCfgEdgeLabel> {
        if (Config.CallTraceDebugAdapterProtocol.get() != DebugAdapterProtocolMode.VARIABLES) {
            return emptySet()
        }
        val res: MutableSet<DWARFCfgEdgeLabel> = mutableSetOf()
        variables.forEach { el ->
            if (!el.inRange(currAddr) && el.inRange(succAddr)) {
                res.add(DWARFCfgEdgeLabel.VariableBecomingLive(this, el))
            }
        }

        /*Explicitly using succAddr here and not currAddr - when a variable becomes life, we already
                want to take into acount the affect*/
        res.addAll(handleDirectMemoryAccess(currIns, succAddr))
        return res
    }

    fun handleDirectMemoryAccess(currIns: SbfInstruction, succAddr: ULong): Set<DWARFCfgEdgeLabel> {
        if (Config.CallTraceDebugAdapterProtocol.get() != DebugAdapterProtocolMode.VARIABLES) {
            return emptySet()
        }
        if(currIns !is SbfInstruction.Mem){
            return emptySet()
        }
        // DWARF's r10 is the frame base, below the instruction's r10
        val frameBase = if (currIns.access.base == STACK_REG) {
            frameBasePointer ?: return emptySet()
        } else {
            0L
        }
        /**
         * When a value of reference type (&Foo) is accessed, this also gives the debugger the field of the value that
         * is accessed. For instance, if Foo is a struct and has a field `bar`, an access at `bar`'s offset gets a
         * [DWARFCfgEdgeLabel.DirectMemoryAccess].
         */
        return variables.filter { it.inRange(succAddr) }.flatMapToSet { sourceVariable ->
            sourceVariable.accessedOffsets(currIns.access.base.r, currIns.access.offset - frameBase).map { (offset, ops) ->
                DWARFCfgEdgeLabel.DirectMemoryAccess(this, sourceVariable, offset, ops, currIns, currIns.value)
            }
        }
    }

    private fun DwarfMethod.toFunctionStart(): DWARFCfgEdgeLabel.ScopeStart {
        return when (this) {
            is InlinedMethod ->
                DWARFCfgEdgeLabel.ScopeStart.InlinedCallee(
                    functionName = this.getMethodName(),
                    callSiteRange = this.getRange(),
                    declRange = this.getDeclRange(),
                    node = this)

            is Subprogram ->
                DWARFCfgEdgeLabel.ScopeStart.SubProgramStart(
                    functionName = this.getMethodName(),
                    declRange = this.getDeclRange(),
                    node = this)
        }
    }

    companion object {
        private data class CacheKey(val scopes: Set<DwarfMethod>, val frameBasePointer: Long?)

        private val callStackLevelCache = mutableMapOf<CacheKey, CallStackLevel>()
        fun create(scopes: Set<DwarfMethod>, frameBasePointer: Long?): CallStackLevel {
            return callStackLevelCache.getOrPut(CacheKey(scopes, frameBasePointer)) {
                CallStackLevel(scopes, frameBasePointer)
            }
        }
    }
}

/**
 * The frame base, as an offset from `r10`: DWARF locates the frame's variables from it (`DW_OP_breg10`,
 * `DW_OP_fbreg`). It is the bottom of the frame's locals, `r10` minus their size, which the binary does not record.
 *
 * A variable that becomes live right after a store of its size to the stack lives where it was stored, which gives
 * the base exactly. A base that most of the variables with such a store agree on, at least two, is taken: a store can
 * be another variable's (one in a neighbouring slot, say), so a single one is not enough.
 *
 * Otherwise: the lowest of the stack [accesses], rounded down to [ALIGNMENT], is the bottom when the code accesses it,
 * which a small function's often does not; and all the frame's [variables] lie below `r10`, so the base is at most
 * minus the end of the highest one (a variable at `+56` in a frame whose code only touches `r10 - 8` makes it at most
 * `-64`). The base is the lower of the two. Only variables of at most [MAX_SIZE_FOR_FRAME_BASE] bytes count: a large
 * one's type may be that of what it points to.
 *
 * A function that [passesStackArguments] (`r5 = r10`) stores the arguments past the fifth of its calls at the bottom
 * of its frame, below its locals, so those stores are not the lowest access. The frame is the one the program was
 * compiled with, which `-solanaStackSize` does not set (a 4 KiB-compiled program run with 8 KiB frames stores them at
 * `r10 - 4072`): the multiple of 4 KiB that holds the lowest access.
 *
 * [storeBefore] gives, for an address, the offset and width of the stack store right before it, if there is one.
 */
fun estimateFrameBase(
    accesses: List<Long>,
    storeBefore: (ULong) -> Pair<Long, Int>?,
    variables: List<Variable>,
    passesStackArguments: Boolean
): Long? {
    data class InFrame(val variable: Int, val offset: Long, val size: Long, val range: AddressRange)
    val inFrame = variables.withIndex().flatMap { (k, variable) ->
        val size = variable.getType().getByteSize().toLong().takeIf { it in 1L..MAX_SIZE_FOR_FRAME_BASE }
            ?: return@flatMap listOf()
        variable.register_locations.mapNotNull { location ->
            when (val op = location.operations.singleOrNull()) {
                is DWARFOperation.FrameOffset -> InFrame(k, op.offset, size, location.range)
                is DWARFOperation.RegisterOffset ->
                    InFrame(k, op.offset, size, location.range).takeIf { op.register.toInt() == STACK_REG.r.value.toInt() }
                else -> null
            }
        }
    }
    // the base keeps every variable below `r10`
    val highest = inFrame.maxOfOrNull { it.offset + it.size }
        ?.let { -Math.floorDiv(it + ALIGNMENT - 1, ALIGNMENT.toLong()) * ALIGNMENT }
    // each variable votes once for every base its stores give
    val votes = inFrame.mapNotNull { v ->
        storeBefore(v.range.start)?.takeIf { (_, width) -> width.toLong() == v.size }
            ?.let { (stored, _) -> v.variable to stored - v.offset }
    }.filter { (_, base) -> highest == null || base <= highest }.toSet()
        .groupingBy { (_, base) -> base }.eachCount()
    votes.maxByOrNull { it.value }?.takeIf { it.value >= 2 && 2 * it.value > votes.values.sum() }?.let { return it.key }

    val lowestAccess = accesses.minOrNull() ?: return highest
    val arguments = if (passesStackArguments) {
        -Math.floorDiv(-lowestAccess + FRAME_SIZE_UNIT - 1, FRAME_SIZE_UNIT) * FRAME_SIZE_UNIT + OUTGOING_ARGUMENTS_AREA
    } else {
        Long.MIN_VALUE
    }
    val lowest = accesses.filter { it >= arguments }.minOrNull()
        ?.let { Math.floorDiv(it, ALIGNMENT.toLong()) * ALIGNMENT }
        ?: return highest
    return highest?.let { minOf(lowest, it) } ?: lowest
}

/**
 * Whether [this] is the user's code: a file the run uploaded. In the keep-names modes, where the ranges give a dump
 * its Rust names and no debugger shows their text, a run that uploaded no Rust source at all (a prebuilt program given
 * by `files`, so the CLI had no crate to collect) also counts any relative path. DWARF names the workspace's own files
 * relative to the compilation directory, and the toolchain's and the registry crates' by absolute path, so a relative
 * path is user code even when its text is not at hand.
 */
@OptIn(Config.DestructiveOptimizationsOption::class)
fun Range.Range.isInSources(): Boolean =
    !Config.CallTraceDebugAdapterProtocolOnlyInSources.get() ||
        this.fileExistsInSourcesDir() ||
        (Config.DestructiveOptimizationsMode.get().keepsNamingAnnotations() &&
            noRustSourcesUploaded && !Paths.get(this.file).isAbsolute)

private val noRustSourcesUploaded by lazy {
    CertoraFileCache.certoraSourcesDir().walk().none { it.extension == "rs" }
}

/**
 * Whether the annotator emits only the labels that name variables ([DWARFCfgEdgeLabel.VariableBecomingLive],
 * [DWARFCfgEdgeLabel.DirectMemoryAccess]), and no debug steps or frames.
 *
 * In [DestructiveOptimizationsModeEnum.ENABLE_KEEP_NAMES] every program is solved after [DWARFNamingMetas] turned the
 * naming labels into metas and dropped the rest unread, so steps and frames would only be carried through the whole
 * front end, about as many of them as naming labels. Not in [DestructiveOptimizationsModeEnum.TWOSTAGE_KEEP_NAMES]:
 * its second round runs on the rule's own program, whose call trace the debugger steps through frame by frame.
 */
@OptIn(Config.DestructiveOptimizationsOption::class)
fun emitsOnlyNames(): Boolean =
    Config.DestructiveOptimizationsMode.get() == DestructiveOptimizationsModeEnum.ENABLE_KEEP_NAMES

/** The labels of [this] that the annotator puts in the program, see [emitsOnlyNames]. */
fun List<DWARFCfgEdgeLabel>.emitted(): List<DWARFCfgEdgeLabel> = letIf(emitsOnlyNames()) { labels ->
    labels.filter { it is DWARFCfgEdgeLabel.VariableBecomingLive || it is DWARFCfgEdgeLabel.DirectMemoryAccess }
}

@Serializable
data class SourceVariableDebugInformation(val variableName: String, val variableType: RustType?, val range: AddressRange, val operations: List<DWARFOperation>) {
    fun inRange(addr: ULong): Boolean {
        return range.inRange(addr)
    }

    override fun toString(): String {
        return "Variable information: $variableName valid in $range and constructed via $operations"
    }
}

/**
 * The offsets into this variable's value, or its referent's if it is a reference, that a memory access at [register]
 * plus [offset] reads or writes, with the operations locating each. A reference that lives in memory (`DW_OP_breg`,
 * `DW_OP_fbreg` without `DW_OP_stack_value`) is just its pointer there: the memory past it holds other variables, not
 * the referent's fields, so an access there names none.
 */
fun SourceVariableDebugInformation.accessedOffsets(
    register: SbfRegister,
    offset: Long
): List<Pair<Offset, List<DWARFOperation>>> =
    operations.splitToOffsets(variableType!!.asNonReferenceType()).mapNotNull { (field, ops) ->
        val registerAccess = ops.getRegisterAccess(register) ?: return@mapNotNull null
        val storedReference = variableType is RustType.Reference &&
            registerAccess !is DWARFOperation.Register && DWARFOperation.StackValue !in ops
        runIf(!storedReference && field == Offset((offset - registerAccess.offset()).toULong())) {
            field to ops
        }
    }

fun List<DWARFOperation>.getRegisterAccess(register: SbfRegister): DWARFOperation.RegisterAccess? {
    val filteredRes = this.filterIsInstance<DWARFOperation.RegisterAccess>().filter {
        when (it) {
            is DWARFOperation.Register -> register.value == it.register.toByte()
            is DWARFOperation.RegisterOffset -> register.value == it.register.toByte()
            is DWARFOperation.FrameOffset -> register == SbfRegister.R10
        }
    }
    if (filteredRes.size > 1) {
        logger.info { "Expecting at most one element in a DWARF operation list matching an register got $filteredRes - (operations are $this)" }
        return null
    }
    check(filteredRes.size <= 1) { "Expecting at most one element in a DWARF operation list matching an register got $filteredRes - all operations are $this" }
    return filteredRes.firstOrNull()
}


fun List<DWARFOperation>.splitOperationsInPieces(variableType: RustType?): Map<Pair<Offset, ULong>, List<DWARFOperation>> {
    if (variableType == null || variableType == RustType.UNKNOWN) {
        return mapOf()
    }
    val offsetToOperations = mutableMapOf<Pair<Offset, ULong>, List<DWARFOperation>>()
    fun storeAsResult(splittedPart: List<DWARFOperation>, offsetFromBase: ULong, width: ULong) {
        if (splittedPart.isNotEmpty()) {
            offsetToOperations[Offset(offsetFromBase) to width] = splittedPart
        }
    }

    val lastSplit = this.fold(listOf<DWARFOperation>() to 0UL) { acc, operation ->
        when (operation) {
            is DWARFOperation.Piece -> {
                val width = (operation.sizeInBits / 8UL)
                storeAsResult(acc.first, acc.second, width)
                val newOffsetFromBase = acc.second + width
                listOf<DWARFOperation>() to newOffsetFromBase
            }

            else -> {
                acc.first.plus(operation) to acc.second
            }
        }
    }

    checkWarn(lastSplit.second <= variableType.getByteSize()) { "The size of the type in the dwarf operation list (${lastSplit.second}) exceeds the variable type size (variable type size: ${variableType.getByteSize()}) - operations list $this, $variableType " }
    //Calling store as Result one last time to persist the remaining part.
    storeAsResult(lastSplit.first, lastSplit.second, variableType.getByteSize() - lastSplit.second)
    return offsetToOperations
}

fun List<DWARFOperation>.splitToOffsets(variableType: RustType?): Map<Offset, List<DWARFOperation>> {
    if (variableType == null || variableType == RustType.UNKNOWN) {
        return mapOf()
    }
    val offsetToOperations = this.splitOperationsInPieces(variableType)
    val flattenedType = variableType.flattenToOffsets()
    val res = mutableMapOf<Offset, List<DWARFOperation>>()

    offsetToOperations.forEachEntry { e ->
        val (operationsOffset, operationsWidth) = e.key
        val operations = e.value
        flattenedType.forEach { offset ->
            if (offset.offset in operationsOffset.offset ..< operationsOffset.offset + operationsWidth) {
                res[offset] = operations
            }
        }
    }
    return res
}

class DebugAnnotatorStats(var pushAnnotations: Int = 0, var popAnnotations: Int = 0, var explicitStepAnnotations: Int = 0, var variableLifeAnnotations: Int = 0, var directAccessAnnotations: Int = 0, var allCommands: Int = 0) {
    private fun debugAnnotationCount(): Int = pushAnnotations + popAnnotations + explicitStepAnnotations + variableLifeAnnotations + directAccessAnnotations
    override fun toString(): String {
        return "Total debug annotations = ${debugAnnotationCount()} (${debugAnnotationCount().toDouble() / allCommands.toDouble()}%)\n" +
            "Number of push annotations = ${pushAnnotations}\n" +
            "Number of pop annotations = ${popAnnotations}\n" +
            "Number of explicit debug steps = ${explicitStepAnnotations}\n"+
            "Number of variable life annotations = ${variableLifeAnnotations}\n"+
            "Number of direct access annotations = ${directAccessAnnotations}\n" +
            "Number of other commands = ${allCommands - debugAnnotationCount()}\n"
    }
}

fun Int.roundDownToMultipleOf(n: Int): Int = Math.floorDiv(this, n) * n
