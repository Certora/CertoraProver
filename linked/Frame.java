// SPDX-License-Identifier: GPL-3.0-only
package linked;

import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.*;
import java.nio.*;
import java.util.*;
import static linked.Paths.*;
import static com.dylibso.chicory.wasm.types.OpCode.*;

/** One module instance per external invocation. Internal calls share its memory. */
final class Frame {
    private final WasmModule module;
    private final Ledger ledger;
    private final Paths path;
    final long address;
    final int invocation;
    private final ByteBuffer initial;
    private final Map<Integer,String> stores = new HashMap<>();
    // Protocol 30 assigns a new even handle on every crossing into a VM,
    // including repeated references to the same host object.
    private final List<Long> objects = new ArrayList<>();

    private String translate(String value, boolean entering) {
        String tag = path.bind(64, "(bvand " + value + " " + val(255) + ")");
        long t = path.concrete(tag);
        if (t < 64) {
            // Only contract errors are modeled. Reject malformed immediate
            // Vals even when guest code constructs them after ABI validation.
            if (t > 14) throw new IllegalArgumentException("invalid Val tag");
            long mask = t <= 2 ? -1L : t <= 5 ? 0xffffffffL : t == 14 ? 0xc0000000000000ffL : 0;
            if (mask != 0 && path.branch(not(eq("(bvand " + value + " " + val(mask) + ")", val(t)))))
                throw new IllegalArgumentException("unsupported Val body");
            // ScVal serialization skips zero groups. Raw equality across a
            // storage round trip is only sound for canonical small symbols.
            if (t == 14) Ledger.decode(path.concrete(value));
            return value;
        }
        if (t != 75 && t != 77) throw new UnsupportedOperationException("object tag " + t);
        long raw = path.concrete(value);
        if (entering) {
            objects.add(raw);
            return val(((objects.size() - 1L) << 33) | t);
        }
        long index = raw >>> 33;
        if ((raw & 0x1ffffffffL) != t || index >= objects.size()
                || (objects.get((int)index) & 255) != t)
            throw new IllegalArgumentException("invalid relative object");
        return val(objects.get((int)index));
    }

    String absolute(String value) { return translate(value, false); }
    private String relative(String value) { return translate(value, true); }

    Frame(WasmModule module, Ledger ledger, long address, int invocation) {
        this.invocation = invocation;
        this.address = address;
        this.module = Objects.requireNonNull(module, "unlinked target");
        this.ledger = ledger;
        path = ledger.path;
        if (module.startSection().isPresent() || module.importSection().stream().anyMatch(i -> !(i instanceof FunctionImport)))
            throw new UnsupportedOperationException("start or non-function import");
        int pages = module.memorySection().map(m -> {
            if (m.memoryCount() != 1) throw new UnsupportedOperationException("multiple memories");
            return m.getMemory(0).limits().initialPages();
        }).orElse(0);
        initial = ByteBuffer.allocate(Math.multiplyExact(pages, 65536)).order(ByteOrder.LITTLE_ENDIAN);
        for (var segment : module.dataSection().dataSegments()) {
            if (!(segment instanceof ActiveDataSegment d) || d.index() != 0 || d.offsetInstructions().getFirst().opcode() != I32_CONST
                    || d.offsetInstructions().stream().skip(1).anyMatch(i -> i.opcode() != END))
                throw new UnsupportedOperationException("dynamic data segment");
            initial.put(Math.toIntExact(d.offsetInstructions().getFirst().operand(0)), d.data());
        }
    }

    private int offset(long pos) {
        if (pos < 0 || pos > initial.capacity() - 8) throw new Ledger.Abort(Ledger.TRAP);
        if (pos % 8 != 0) throw new UnsupportedOperationException("unaligned access");
        return (int)pos;
    }
    String load(long pos) {
        int i = offset(pos);
        return stores.getOrDefault(i, val(initial.getLong(i)));
    }

    // Guest loads can use private memory. Host bulk operations require the
    // named export and check the whole slice, including empty ranges.
    void checkHostRange(long pos, long bytes) {
        for (int i = 0; i < module.exportSection().exportCount(); i++) {
            var e = module.exportSection().getExport(i);
            if (e.name().equals("memory") && e.exportType() == ExternalType.MEMORY && e.index() == 0) {
                if (pos > initial.capacity() - bytes) throw new Ledger.Abort(Ledger.TRAP);
                return;
            }
        }
        throw new IllegalArgumentException("missing memory export");
    }

    String invoke(String name, List<String> args) {
        for (int i = 0; i < module.exportSection().exportCount(); i++) {
            Export e = module.exportSection().getExport(i);
            if (e.name().equals(name) && e.exportType() == ExternalType.FUNCTION) {
                checkAbi(type(e.index()));
                return absolute(call(e.index(), args.stream().map(this::relative).toList(), 0));
            }
        }
        throw new IllegalArgumentException("missing linked export " + name);
    }

    private FunctionType type(int id) {
        int n = module.importSection().importCount();
        int idx = id < n ? ((FunctionImport)module.importSection().getImport(id)).typeIndex()
                         : module.functionSection().getFunctionType(id - n);
        FunctionType t = module.typeSection().getType(idx);
        if (t.returns().size() != 1 || !t.returns().getFirst().isInteger()
                || t.params().stream().anyMatch(v -> !v.isInteger()))
            throw new UnsupportedOperationException("unsupported signature " + t);
        return t;
    }

    private static void checkAbi(FunctionType t) {
        if (t.returns().getFirst() != ValueType.I64 || t.params().stream().anyMatch(v -> v != ValueType.I64))
            throw new UnsupportedOperationException("non-Val ABI");
    }

    private record Block(int start, int end, int alternative, int height, boolean loop, int results) {
        int branch(Deque<String> stack) {
            // A loop branch targets its header (no parameters). A forward
            // branch carries the result across any discarded temporaries.
            String result = !loop && results == 1 ? stack.pop() : null;
            while (stack.size() > height) stack.pop();
            if (stack.size() != height) throw new IllegalStateException("branch stack");
            if (result != null) stack.push(result);
            return loop ? start : end - 1;
        }
    }
    private static Block block(List<AnnotatedInstruction> code, int start, int height) {
        var op = code.get(start);
        int results = switch ((int)op.operand(0)) {
            case 0x40 -> 0;
            case 0x7f, 0x7e -> 1; // i32, i64
            default -> throw new UnsupportedOperationException("unsupported block type " + op);
        };
        int depth = 0, alternative = -1;
        for (int i = start + 1; i < code.size(); i++) {
            switch (code.get(i).opcode()) {
                case BLOCK, LOOP, IF -> depth++;
                case ELSE -> { if (depth == 0) alternative = i; }
                case END -> { if (depth-- == 0) return new Block(start, i, alternative, height, op.opcode() == LOOP, results); }
                default -> { }
            }
        }
        throw new IllegalArgumentException("missing end");
    }

    private String call(int id, List<String> args, int depth) {
        if (depth > 128) throw new IllegalStateException("function depth exceeded");
        FunctionType signature = type(id);
        if (args.size() != signature.params().size()) throw new IllegalArgumentException("arity");
        int index = id - module.importSection().importCount();
        if (index < 0) {
            var imp = module.importSection().getImport(id);
            checkAbi(signature);
            return relative(ledger.host(this, imp.module() + "." + imp.name(),
                    args.stream().map(this::absolute).toList()));
        }
        var body = module.codeSection().functionBodies()[index];
        var code = body.instructions();
        var locals = new ArrayList<>(args);
        for (var t : body.localTypes()) {
            if (!t.isInteger()) throw new UnsupportedOperationException("noninteger local");
            locals.add(t == ValueType.I64 ? val(0) : word(0));
        }
        var stack = new ArrayDeque<String>();
        var blocks = new ArrayDeque<Block>();
        for (int pc = 0; pc < code.size(); pc++) {
            if (--ledger.fuel < 0) throw new IllegalStateException("instruction bound exceeded");
            var op = code.get(pc);
            int n = op.operandCount() == 0 ? 0 : (int)op.operand(0);
            switch (op.opcode()) {
                case BLOCK, LOOP, IF -> {
                    boolean skip = op.opcode() == IF && !path.branch(not(eq(stack.pop(), word(0))));
                    var b = block(code, pc, stack.size());
                    blocks.push(b);
                    if (skip) pc = b.alternative >= 0 ? b.alternative : b.end - 1;
                }
                case ELSE -> pc = blocks.element().end - 1;
                case END -> {
                    if (blocks.isEmpty()) return stack.pop();
                    var b = blocks.pop();
                    if (stack.size() != b.height + b.results) throw new IllegalStateException("block stack");
                }
                case BR, BR_IF, BR_TABLE -> {
                    if (op.opcode() == BR_IF && !path.branch(not(eq(stack.pop(), word(0))))) break;
                    if (op.opcode() == BR_TABLE) {
                        String indexValue = stack.pop();
                        int i = 0;
                        while (i < op.operandCount() - 1 && !path.branch(eq(indexValue, word(i)))) i++;
                        n = (int)op.operand(i);
                    }
                    if (n == blocks.size()) return stack.pop();
                    for (int i = 0; i < n; i++) blocks.pop();
                    pc = blocks.element().branch(stack);
                }
                case CALL -> {
                    var argv = new ArrayList<String>();
                    for (var ignored : type(n).params()) argv.addFirst(stack.pop());
                    stack.push(call(n, argv, depth + 1));
                }
                case RETURN -> { return stack.pop(); }
                case UNREACHABLE -> throw new Ledger.Abort(Ledger.TRAP);
                case DROP -> stack.pop();
                case NOP -> { }
                case LOCAL_GET -> stack.push(locals.get(n));
                case LOCAL_SET -> locals.set(n, stack.pop());
                case LOCAL_TEE -> locals.set(n, stack.element());
                case I32_CONST -> stack.push(word(n));
                case I64_CONST -> stack.push(val(op.operand(0)));
                case I64_STORE -> {
                    String v = stack.pop();
                    stores.put(offset(path.concrete(stack.pop()) + op.operand(1)), v);
                }
                case I64_LOAD -> stack.push(load(path.concrete(stack.pop()) + op.operand(1)));
                case I32_WRAP_I64 -> stack.push(path.bind(32, "((_ extract 31 0) " + stack.pop() + ")"));
                case I64_EXTEND_I32_U -> stack.push(path.bind(64, "((_ zero_extend 32) " + stack.pop() + ")"));
                case I64_EQZ, I32_EQZ -> stack.push(bool(eq(stack.pop(), op.opcode() == I64_EQZ ? val(0) : word(0))));
                default -> {
                    String right = stack.pop(), left = stack.pop();
                    stack.push(binary(op.opcode(), left, right));
                }
            }
        }
        throw new IllegalStateException("unterminated function");
    }

    private String bool(String condition) {
        return path.bind(32, "(ite " + condition + " " + word(1) + " " + word(0) + ")");
    }

    private String binary(OpCode op, String a, String b) {
        if (op == I64_EQ || op == I64_NE) return bool(op == I64_EQ ? eq(a,b) : not(eq(a,b)));
        if (op == I64_REM_U && path.branch(eq(b, val(0)))) throw new Ledger.Abort(Ledger.TRAP);
        if (op == I64_SHL || op == I64_SHR_S || op == I64_SHR_U) b = "(bvand " + b + " " + val(63) + ")";
        String f = switch (op) {
            case I64_ADD -> "bvadd";
            case I64_SUB -> "bvsub";
            case I64_AND, I32_AND -> "bvand";
            case I64_OR, I32_OR -> "bvor";
            case I64_XOR -> "bvxor";
            case I64_SHL -> "bvshl";
            case I64_SHR_S -> "bvashr";
            case I64_SHR_U -> "bvlshr";
            case I64_REM_U -> "bvurem";
            case I64_LT_S -> "bvslt";
            case I64_LT_U -> "bvult";
            case I64_GT_U -> "bvugt";
            case I64_GT_S -> "bvsgt";
            case I64_LE_S -> "bvsle";
            case I64_LE_U -> "bvule";
            case I64_GE_S -> "bvsge";
            case I64_GE_U -> "bvuge";
            default -> throw new UnsupportedOperationException(op.name());
        };
        String expr = "(" + f + " " + a + " " + b + ")";
        return switch (op) {
            case I64_LT_S, I64_LT_U, I64_GT_S, I64_GT_U, I64_LE_S, I64_LE_U, I64_GE_S, I64_GE_U -> bool(expr);
            case I32_AND, I32_OR -> path.bind(32, expr);
            default -> path.bind(64, expr);
        };
    }
}
