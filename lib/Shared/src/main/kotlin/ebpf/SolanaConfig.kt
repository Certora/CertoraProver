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

import cli.ConversionException
import cli.Converter
import config.ConfigType
import org.apache.commons.cli.Option
import org.jetbrains.annotations.TestOnly

/**
 * Selects which TAC memory splitter is used to translate SBF memory accesses.
 *
 * - [PTA]:          one ByteMap per pointer-analysis cell; requires the pointer analysis to succeed.
 * - [Scalar]:       one ByteMap per memory region (heap/input/globals/external) plus scalars for stack;
 *                   driven by the scalar domain; strictly coarser than [PTA] but independent of PTA results.
 * - [ScalarSingle]: same as [Scalar] for stack/intrinsics/range-assumes, but uses a single ByteMap for all
 *                   non-stack memory. Trades model-level region non-aliasing for a TAC encoding that the
 *                   bytemap inliner/scalarizer can actually optimize (no ite-dispatched stores).
 * - [Dummy]:        a single ByteMap for all non-stack memory (no disambiguation). Selected by the legacy
 *                   flag `--solanaUsePTA false`.
 */
enum class MemorySplitter(val configString: String) {
    PTA(configString = "pta"),
    Scalar(configString = "scalar"),
    ScalarSingle(configString = "scalar-single"),
    Dummy(configString = "dummy"),
}

val MemorySplitterConverter = Converter {
    MemorySplitter.entries.find { mode -> mode.configString == it.lowercase() }
        ?: throw ConversionException(it, MemorySplitter::class.java)
}

/** Static object that contains all the Solana CLI options **/
object SolanaConfig {
    val InlineFilePath = object : ConfigType.StringCmdLine(
        "cvt_inlining.txt",
        Option(
            "solanaInlining",
            true,
            "Path to file used to decide which functions should be inlined or not. [default:\"cvt_inlining.txt\"]"
        )
    ){}

    val SummariesFilePath = object : ConfigType.StringCmdLine(
        "cvt_summaries.txt",
        Option(
            "solanaSummaries",
            true,
            "Path to file that contains function summaries. [default:\"cvt_summaries.txt\"]"
        )
    ){}

    // If `-ruleSanityChecks basic` then only clvr vacuity checks are enabled.
    // If `-ruleSanityChecks advanced` then cvlr + tac vacuity checks are enabled.
    // This option is useful when it is false so that we only run tac vacuity checks.
    val EnableCvlrVacuity = object : ConfigType.BooleanCmdLine(
        true,
        Option(
            "solanaCvlrVacuity",
            true,
            "Enable clvr vacuity checks. [default: true]"
        )
    ) {}

    val EnableCpiAnalysis = object : ConfigType.BooleanCmdLine(
        // This feature is experimental for the moment, so we turn it off by default
        false,
        Option(
            "solanaCpiAnalysis",
            true,
            "Enable CPI calls analysis. [default: false]"
        )
    ) {}


    // Disassembling options
    val StackFrameSize = object : ConfigType.IntCmdLine(
        4096,
        Option(
            "solanaStackSize", true,
            "Size of the stack frame for SBF programs. [default: 4096]"
        )
    ) {
        override fun check(newValue: Int): Boolean {
            return (newValue >= 4096 && newValue % 4096 == 0)
        }
    }

    val SkipCallRegInst = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaSkipCallRegInst",
            true,
            "Skip callx instructions. If enabled the analysis might be unsound. [default: false]"
        )
    ) {}

    @TestOnly
    val DefactoSemantics = object : ConfigType.BooleanCmdLine(
        true,
        Option(
            "solanaDefactoSemantics",
            true,
            "Assume the behavior that compilers actually implement and rely on in practice [default: true]"
        )
    ) {}

    // PTA options
    @Deprecated(
        "Use SolanaConfig.MemorySplitter instead. The legacy CLI flag --solanaUsePTA is kept for " +
            "backward compatibility; --solanaUsePTA false is equivalent to --solanaMemorySplitter dummy.",
        ReplaceWith("MemorySplitter")
    )
    val UsePTA = object : ConfigType.BooleanCmdLine(
        true,
        Option(
            "solanaUsePTA",
            true,
            "DEPRECATED: use --solanaMemorySplitter instead. " +
                "Enable pointer analysis. If disabled the analysis might be unsound. [default: true]"
        )
    ) {}

    val MemorySplitter = ConfigType.CmdLine(
        converter = MemorySplitterConverter,
        default = sbf.MemorySplitter.PTA,
        option = Option(
            "solanaMemorySplitter",
            true,
            "Which TAC memory splitter to use: pta | scalar | scalar-single | dummy. " +
                "`pta` uses the pointer analysis; `scalar` uses the scalar domain with one ByteMap per region; " +
                "`scalar-single` uses the scalar domain with a single ByteMap for all non-stack memory " +
                "(loses region non-aliasing but produces TAC the bytemap optimizers can handle); " +
                "`dummy` uses a single ByteMap for all non-stack memory (no disambiguation). " +
                "The legacy flag `--solanaUsePTA false` forces `dummy` regardless of this setting. [default: pta]"
        )
    )

    /**
     * Resolves the active memory splitter, honoring the legacy [UsePTA] flag.
     *
     * `--solanaUsePTA false` (legacy) forces [sbf.MemorySplitter.Dummy] regardless of [MemorySplitter].
     * Otherwise, the value of [MemorySplitter] is returned.
     */
    @Suppress("DEPRECATION")
    fun memorySplitter(): MemorySplitter =
        if (!UsePTA.get()) { sbf.MemorySplitter.Dummy } else { MemorySplitter.get() }

    @TestOnly
    val OptimisticPTAJoin = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaOptimisticJoin",
            true,
            "The join of a pointer and dangling pointer always chooses the pointer. [default: false]"
        )
    ) {}

    private val OptimisticPTAJoinWithStackPtr = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaOptimisticJoinWithStackPtr",
            true,
            "The join of a stack pointer and non-stack pointer chooses the stack pointer. " +
                      "The flag ${OptimisticPTAJoin.name} must be enabled [default: false]"
        )
    ) {}

    @TestOnly
    val OptimisticPTAOverlaps = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaOptimisticOverlaps",
            true,
            "At a join, overlapping pointers between the two branches are propagated. [default: false]"
        )
    ) {}

    val ForgetOnUntrackedStackLoad = object : ConfigType.BooleanCmdLine(
        true,
        Option(
            "solanaForgetOnUntrackedStackLoad",
            true,
            "If the pointer analysis loads from a stack offset that is currently marked as " +
                "inaccessible (untracked) forget the loaded register and continue, instead " +
                "of throwing an error. [default: true]"
        )
    ) {}

    val SlicerBackPropagateThroughAsserts = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaSlicerThroughAsserts",
            true,
            "Optimistically backward propagate necessary preconditions through asserts. " +
                      "Enabling this flag might be unsound if a failing assertion lies on a dead path " +
                      "marked by the backward analysis. [default: false]"
        )
    ) {}

    private val OptimisticDealloc = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaOptimisticDealloc",
            true,
            "Optimistically dealloc memory without proving the pointer analysis that the deallocated " +
                      "memory does not represent multiple concrete memory objects [default: false]"
        )
    ) {}

    @TestOnly
    val OptimisticMemcpyPromotion = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaOptimisticMemcpyPromotion",
            true,
            "Optimistically promote load-store pairs to memcpy even when the analysis cannot prove that: " +
                      "(1) source and destination do not overlap, and (2) it is safe to reorder store next to the load. " +
                      "[default: false]"
        )
    ) {}

    private val OptimisticMemcmp = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaOptimisticMemcmp",
            true,
            "Optimistically assume that the memory regions to be compared are word-aligned. [default: false]"
        )
    ) {}

    val OptimisticMemset = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaOptimisticMemset",
            true,
            "Optimistically assume that the bytes of a non-zero memset on non-stack memory are read as words " +
                "of -solanaWordSize bytes, and store the repeated byte at each offset where a whole word fits. " +
                "Also truncates narrow non-stack loads, non-constant register stores, non-stack-source " +
                "memcpy_zext, and memcpy_trunc copies to their width (plain equal-width memcpy is not truncated). " +
                "Not enabled by -solanaDefactoSemantics. [default: false]"
        )
    ) {}

    val HavocUnresolvedCalls = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaHavocUnresolvedCalls",
            true,
            "A call that is neither inlined nor summarized may write any data reachable from its pointer " +
                "arguments, rather than nothing. The pointers stored in that memory are assumed unchanged, " +
                "and a stack argument may write up to the end of its frame. cvlr's memhavoc_c writes only the " +
                "stack bytes it is given, or the whole heap object, and core::slice::memchr::memchr_aligned " +
                "only its result. " +
                "core::ptr::drop_in_place, core::fmt::write and the fmt methods of the formatting traits are " +
                "assumed to write nothing the rule reads. " +
                "The Prover reports each function that this or another assumption affects. Only the " +
                "pta memory splitter (the default) writes memory in TAC; with another -solanaMemorySplitter the " +
                "calls are reported as not modeled. [default: false]"
        )
    ) {}

    private val OptimisticNoMemmove = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaOptimisticNoMemmove",
            true,
            "Optimistically replace memmove with memcpy [default: false]"
        )
    ) {}

    private val OptimisticScalarAnalysis = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaOptimisticScalarAnalysis",
            true,
            "Optimistically assume that stores to unknown memory regions either: " +
                "(1) target non-stack memory, or (2) do not overwrite stack locations that are live. " +
                "[default: false]"
        )
    ) {}

    val AggressiveGlobalDetection = object : ConfigType.BooleanCmdLine(
        true,
        Option(
            "solanaAggressiveGlobalDetection",
            true,
            "Interpret a read access to an address x in the global segment (data.ro) as a global variable at x. " +
                "Caveat: this option treats x as an independent global variable even if in reality it is part of some " +
                "aggregate global object (e.g., when x is an element of some global array). [default: true]"
        )
    ) {}

    val ScalarMaxVals = object : ConfigType.IntCmdLine(
        32,
        Option(
            "solanaScalarMaxVals", true,
            "Maximum number of values tracked by the scalar domain for registers and stack. [default: 32]"
        )
    ) {
        override fun check(newValue: Int) = newValue >= 1
    }

    val UseScalarPredicateDomain = object : ConfigType.BooleanCmdLine(
        true,
        Option(
            "solanaUseScalarPredicateDomain", true,
            "If true then the Scalar+Predicate domain is used by the Memory domain, else the Scalar domain. [default: true]."
        )
    ) {}

    @Deprecated(
        "This option will be removed in a future release.  Remove uses of " +
            "SolanaConfig.EnablePTAPseudoCanonicalize; the CLI flag " +
            "--solanaEnablePTAPseudoCanonicalize is kept only for backwards-compatibility " +
            "and currently has no effect on analysis behavior."
    )
    val EnablePTAPseudoCanonicalize = object : ConfigType.BooleanCmdLine(
        true,
        Option(
            "solanaEnablePTAPseudoCanonicalize",
            true,
            "DEPRECATED: this option has no effect. [default: true]"
        )
    ) {}

    val SanityChecks = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaSanityChecks",
            true,
            "Enable expensive sanity checks in the pointer analysis. [default: false]"
        )
    ) {}

    val PrintDevMsg = object : ConfigType.BooleanCmdLine(
        true,
        Option(
            "solanaPrintDevMsg",
            true,
            "If an error happens, then it prints extra information for developers. [default: true]"
        )
    ) {}

    val PTAGraphVerbosity = object : ConfigType.IntCmdLine(
        0,
        Option(
            "solanaPTAGraphVerbosity",
            true,
            "Verbosity level when printing the points-to graph. " +
                "0 = minimal (registers + graph); 1 = + unmaterialized stack; " +
                "2 = + untracked stack fields; 3 = + scratch registers. [default: 0]"
        )
    ) {
        override fun check(newValue: Int) = newValue >= 0
    }

    val MaxSilencedPTAErrors = object : ConfigType.IntCmdLine(
        0,
        Option(
            "solanaMaxSilencedPTAErrors",
            true,
            "Maximum number of PTA errors to silence by inserting an assert(false) at the error location, " +
                "so the verifier can continue past each error and produce a counterexample for it. [default: 0]"
        )
    ) {
        override fun check(newValue: Int) = newValue >= 0
    }

    // CFG optimizations
    val SlicerIter = object : ConfigType.IntCmdLine(
        6,
        Option(
            "solanaSlicerIter", true,
            "Number of times the slicer+pta optimizations loop is executed. [default: 6]"
        )
    ) {}

    val EnableRemovalOfCFGDiamonds = object : ConfigType.BooleanCmdLine(
        true,
        Option(
            "solanaRemoveCFGDiamonds",
            true,
            "Remove CFG diamonds by inserting select instructions [default: true]"
        )
    ) {}

    val DebugSlicer = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaDebugSlicer",
            true,
            "Print debugging messages from the slicer and scalar domain [default: false]"
        )
    ) {}

    val AssertOnPanic = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaAssertOnPanic",
            true,
            "Replace calls that always fail with calls to \"assert(false)\" [default: false]"
        )
    ) {}

    val PromoteMathIntrinsics = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaPromoteMathIntrinsics",
            true,
            "Promote sequences of low-level instructions that implement math intrinsics " +
                "(e.g., u128 wrapping add/sub) to dedicated intrinsic calls. [default: false]"
        )
    ) {}

    // TAC options
    val AddMemLayoutAssumptions = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaAddMemLayoutAssumptions",
            true,
            "Add extra assumptions in TAC to restrict valid ranges of addresses. [default: false]"
        )
    ) {}

    val CvtNondetAccountInfo = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaCvtNondetAccountInfo",
            true,
            "This is a TAC encoding option. " +
                "If enabled then apply TAC summary on CVT_nondet_account_info. " +
                "If disabled then the function is a non-op [default: false]." +
                "For Anchor-based projects, this flag should be true."
        )
    ) {}

    val WordSize = object : ConfigType.IntCmdLine(
        8,
        Option(
            "solanaWordSize", true,
            "Fixed word size in bytes (1, 2, 4, or 8) used for TAC encoding of memcmp instructions, " +
                "and for the words of an optimistic non-stack memset. [default: 8]"
        )
    ) {
        override fun check(newValue: Int): Boolean {
            return newValue == 1 || newValue == 2 || newValue == 4 || newValue == 8
        }
    }

    val TACOptLevel = object : ConfigType.IntCmdLine(
        0,
        Option(
            "solanaTACOptimize",
            true,
            "Perform TAC-to-TAC optimizations still as part of the Solana front-end. " +
                       "[default: 0 (no optimization)]"
        )
    ) {
        override fun check(newValue: Int) = newValue >= 0
    }

    val UseLegacyTACOpt = object : ConfigType.BooleanCmdLine(
        true,
        Option(
            "solanaUseLegacyTACOptimize",
            true,
            "Use old set of TAC optimizations [default: true]"
        )
    ) {}

    val UseTACMathInt = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaTACMathInt",
            true,
            "Use mathematical integers in cases where it is sound (e.g., __multi3, __udivi3, etc). " +
                      "Disable this option if -useBitVectorTheory true. [default: false]"
        )
    ) {}

    val TACSoundSignedMath = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaTACSoundSignedMath",
            true,
            "Enable experimental sound signed math in TAC. [default: false]"
        )
    ) {}

    val TACOptimisticOverflowOptimization = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaTACOptimisticOverflowOptimization",
            true,
            "Enable optimistic overflow optimization in TAC. [default: false]"
        )
    ) {}

    val TACRentDeterministicReturn = object : ConfigType.BooleanCmdLine(
        true,
        Option(
            "solanaTACRentDeterministicReturn",
            true,
            "Assume that repeated calls to sol_get_rent_sysvar return the same value in r0. [default: true]"
        )
    ) {}

    val TACClockDeterministicReturn = object : ConfigType.BooleanCmdLine(
        true,
        Option(
            "solanaTACClockDeterministicReturn",
            true,
            "Assume that repeated calls to sol_get_clock_sysvar return the same value in r0. [default: true]"
        )
    ) {}

    val TACPromoteOverflow = object : ConfigType.BooleanCmdLine(
        true,
        Option(
            "solanaTACPromoteOverflow",
            true,
            "Detect overflow checks (e.g., checked_add and saturating_add) and promote them to convenient " +
                      "overflow checks in TAC. [default: true]"
        )
    ) {}

    val UseTACSignedMath = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaTACSignedArithmetic",
            true,
            "Experimental flag for supporting signed math in TAC. [default: false]"
        )
    ) {}

    val UseTACFPDualEncoding = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaTACFPDualEncoding",
            true,
            "Use special TAC encoding for f64 operations by having a ghost integer value for f64 numbers that can be represented precisely by u64 [default: false]"
        )
    ) {}

    val HeapSize = object : ConfigType.IntCmdLine(
        32768,
        Option(
            "solanaHeapSize", true,
            "Bound in bytes on the heap allocation sites in a translated rule. " +
            "Each allocation site in the rule's inlined program gets its own heap addresses and nothing is freed, " +
            "so this bounds the sum of the sizes of all allocation sites, not the program's runtime heap usage. " +
            "A program well within the 32 KB SBF runtime heap can exceed it. [default: 32_768]"
        )
    ) {}

    val TACHeapAllocSize = object : ConfigType.IntCmdLine(
        512,
        Option(
            "solanaTACHeapAllocSize", true,
            "Default size in bytes of an unknown heap allocation. This size is used by the TAC symbolic allocator. [default: 512]"
        )
    ) {}

    val TACExternalAllocSize = object : ConfigType.IntCmdLine(
        64,
        Option(
            "solanaTACExternalAllocSize", true,
            "Default size of an unknown external allocation. This size is used by the TAC symbolic allocator. [default: 64]"
        )
    ) {}

    val TACMinSizeForCalltrace = object : ConfigType.IntCmdLine(
        300,
        Option(
            "solanaMinSizeForCalltrace", true,
            "Minimum size of an inlined function to be mentioned in the calltrace. " +
                       "This size is estimated by the number of SBF instructions before any frontend optimization. " +
                       "Thus, the actual size after all TAC optimizations will be usually smaller than this size. " +
                       "[default: 300]"
        )
    ) {
        override fun check(newValue: Int) = newValue >= 0
    }

    val TACMaxUnfoldedMemset = object : ConfigType.IntCmdLine(
        256,
        Option(
            "solanaTACMaxUnfoldedMemset",
            true,
            "If length of memset is less or equal than this number then memset is translated as multiple byte" +
                     "map stores. [default: 256]"
        )
    ) {}

    val TACAccountWrites = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaTACAccountWrites",
            true,
            "Enable TAC instrumentation that tracks which Solana accounts have been written. " +
                "Required for CVT_is_account_written to return meaningful results. " +
                "When disabled, that query is havocked. [default: false]"
        )
    ) {}

    val TACMaxGlobalInit = object : ConfigType.IntCmdLine(
        256,
        Option(
            "solanaTACMaxGlobalInit",
            true,
            "A read-only global is initialized when the number of bytes is at most this number. [default: 256]"
        )
    ) {}

    val TACMaxWritableGlobalInit = object : ConfigType.IntCmdLine(
        64,
        Option(
            "solanaTACMaxWritableGlobalInit",
            true,
            "A writable global is initialized when the number of bytes is at most this number. [default: 64]"
        )
    ) {}

    // Printing options

    val PrintOriginalToStdOut = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaPrintOriginal",
            false,
            "Print all SBF CFGs before inlining to standard output. [default: false]"
        )
    ) {}

    // We keep this option for cases where displaying a .dot file can be very expensive.
    val PrintAnalyzedToStdOut = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaPrintAnalyzed",
            false,
            "Print the final SBF CFG after inlining and slicing to standard output. [default: false]"
        )
    ) {}

    val PrintAnalyzedToDot = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaPrintAnalyzedToDot",
            false,
            "Generate a dot file with the final SBF CFG after inlining and slicing and " +
                "stores in the \"outputs\" directory. [default: false]"
        )
    ) {}

    val DumpPTAGraphsToDot: ConfigType.StringSetCmdLine = object : ConfigType.StringSetCmdLine(
        null,
        Option("solanaDumpPTAGraphsToDot",
            true,
            "Set of SBF basic block names. For each specified block, its PTA graph will be dumped into a separate .dot file. " +
                "The block names must match those shown by ${PrintAnalyzedToDot.name}."
        ),
    ) {}

    val PrintSbfToJson = object : ConfigType.BooleanCmdLine(
        true,
        Option(
            "solanaPrintSbfToJson",
            true,
            "Generate a json file with the final SBF CFG after inlining and slicing and " +
                "stores it in the \"outputs\" directory. [default: true]"
        )
    ) {}

    val PrintInvariantsAt: ConfigType.StringSetCmdLine = object : ConfigType.StringSetCmdLine(
        null,
        Option("solanaPrintInvariantsAt",
            true,
            "Set of strings. Each is matched verbatim against either a block label " +
                "(as printed by the SBF CFG dump) or an instruction's bytecode address rendered " +
                "as '0x' + lowercase hex. When set, the scalar and memory analyses print " +
                "their internal state only at matching blocks/instructions. This option has only effect " +
                "when either -Dlevel.sbf.scalar.analysis or -Dlevel.sbf.memory.analysis is enabled."
        )
    ) {}

    val PrintTACToStdOut = object : ConfigType.BooleanCmdLine(
        false,
        Option(
            "solanaPrintTAC",
            false,
            "Print the TAC program (before loop unrolling) to standard output. [default: false]"
        )
    ) {}

    private val rustVecLayoutDefault = cli.RustVecLayout(
        cli.RustVecLayout.Field.CAPACITY,
        cli.RustVecLayout.Field.DATA,
        cli.RustVecLayout.Field.LENGTH
    )
    val RustVecLayout = object : ConfigType.RustVecLayout(
        default = rustVecLayoutDefault,
        Option(
            "rustVecLayout", true,
            "Describes the memory layout of the fields in a vector in Rust. Must be a colon-separated list of: `${cli.RustVecLayout.DATA_STR}`, " +
                "`${cli.RustVecLayout.CAPACITY_STR}`, and `${cli.RustVecLayout.LENGTH_STR}`. " +
                "For example, `$rustVecLayoutDefault` states that in memory we find first the pointer to the capacity, then the data, and then the length. " +
                "[default=$rustVecLayoutDefault]"
        ),
    ) {}

    val AssertFilter: ConfigType.AssertFilterCmdLine = object : ConfigType.AssertFilterCmdLine(
        null,
        Option(
            "solanaAssertFilter",
            true,
            "Filter which asserts to verify by index (1-based) or by file location. " +
                "Accepts comma-separated indices (e.g., '1,2,3') or file locations (e.g., 'spec.rs:10,spec.rs:30'). " +
                "File locations match assertions whose CVL_RANGE starts at the specified line. " +
                "Only effective when -multiAssertCheck is enabled. " +
                "[default: null (verify all)]"
        )
    ) {}

    val DumpDwarfDebugInfoInReports: ConfigType.BooleanCmdLine = object : ConfigType.BooleanCmdLine(
        false,
        Option("dumpDwarfDebugInfoInReports",
            false,
            "Dump all dwarf info that was added after CFG construction to the .dot files and dumps added annotation in TAC dumps."
        ),
    ) {}

    fun optimisticJoin() = DefactoSemantics.get() || OptimisticPTAJoin.get()
    fun optimisticOverlaps() = DefactoSemantics.get() || OptimisticPTAOverlaps.get()
    fun optimisticMemcpyPromotion() = DefactoSemantics.get() || OptimisticMemcpyPromotion.get()
    fun optimisticMemcmp() = DefactoSemantics.get() || OptimisticMemcmp.get()
    fun optimisticMemset() = OptimisticMemset.get()
    fun optimisticNoMemmove() = DefactoSemantics.get() || OptimisticNoMemmove.get()
    fun optimisticScalarAnalysis(): Boolean = DefactoSemantics.get() || OptimisticScalarAnalysis.get()

    fun optimisticDealloc(): Boolean = OptimisticDealloc.get()
    fun optimisticJoinWithStackPtr(): Boolean = optimisticJoin() && OptimisticPTAJoinWithStackPtr.get()
}

