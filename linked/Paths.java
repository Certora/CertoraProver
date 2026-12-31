// SPDX-License-Identifier: GPL-3.0-only
package linked;

import java.io.*;
import java.util.*;

/** Exhaustive bounded path exploration. Every fork starts with fresh VM and solver state. */
public final class Paths implements AutoCloseable {
    private final Process solver;
    private final PrintWriter input;
    private final BufferedReader output;
    private final Deque<List<Boolean>> pending;
    private final List<Boolean> prefix;
    private final List<Boolean> taken = new ArrayList<>();
    private final List<String> inputs = new ArrayList<>();
    private int next, checks;
    private boolean started;

    public interface Rule { void run(Paths path) throws Exception; }
    public static final class Violation extends AssertionError {
        Violation(String message) { super(message); }
    }

    public static int verify(String name, Rule rule) throws Exception {
        var work = new ArrayDeque<List<Boolean>>();
        work.push(List.of());
        int paths = 0, checks = 0;
        while (!work.isEmpty()) {
            if (++paths > 256) throw new IllegalStateException("path bound exceeded");
            try (var path = new Paths(work)) {
                rule.run(path);
                if (!path.started || path.checks == 0 || path.taken.size() < path.prefix.size()
                        || !path.feasible("true")) throw new IllegalStateException("unproved or vacuous path");
                checks += path.checks;
            }
        }
        System.out.printf("VERIFIED %s: %d feasible paths, %d assertions%n", name, paths, checks);
        return paths;
    }

    private Paths(Deque<List<Boolean>> work) throws IOException {
        pending = work;
        prefix = work.pop();
        solver = new ProcessBuilder("z3", "-in", "-t:10000").redirectError(ProcessBuilder.Redirect.INHERIT).start();
        input = new PrintWriter(solver.getOutputStream());
        output = solver.inputReader();
        input.println("(set-logic QF_BV)");
    }

    private String read() {
        input.flush();
        try {
            String s = output.readLine();
            if (s == null || s.startsWith("(error")) throw new IllegalStateException("Z3: " + s);
            return s;
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private boolean feasible(String condition) {
        input.println("(push) (assert " + condition + ") (check-sat)");
        String answer = read();
        input.println("(pop)");
        return switch (answer) {
            case "sat" -> true;
            case "unsat" -> false;
            default -> throw new IllegalStateException("no solver verdict: " + answer);
        };
    }

    public static String val(long n) { return "#x" + HexFormat.of().toHexDigits(n); }
    static String word(int n) { return "#x" + HexFormat.of().toHexDigits(n); }
    public static String eq(String a, String b) { return "(= " + a + " " + b + ")"; }
    static String not(String b) { return "(not " + b + ")"; }

    public String u32() {
        if (started) throw new IllegalStateException("late input");
        String name = "arg" + inputs.size();
        inputs.add(name);
        input.println("(declare-const " + name + " (_ BitVec 32))");
        return bind(64, "((_ zero_extend 32) " + name + ")");
    }

    public void assume(String condition) {
        if (started) throw new IllegalStateException("late assumption");
        input.println("(assert " + condition + ")");
    }

    void start() {
        if (!started && !feasible("true")) throw new IllegalStateException("infeasible preconditions");
        started = true;
    }

    String bind(int bits, String expr) {
        String name = "v" + next++;
        input.printf("(define-fun %s () (_ BitVec %d) %s)%n", name, bits, expr);
        return name;
    }

    // Re-execute exactly one sibling for each genuinely symbolic branch. Only
    // split decisions need recording: deterministic tests have one feasible side.
    boolean branch(String test) {
        boolean yes = feasible(test), no = feasible(not(test));
        if (!yes && !no) throw new IllegalStateException("inconsistent path");
        if (!yes || !no) return yes;
        boolean choice = taken.size() < prefix.size() && prefix.get(taken.size());
        if (taken.size() >= prefix.size()) {
            var sibling = new ArrayList<>(taken);
            sibling.add(true);
            pending.push(sibling);
        }
        taken.add(choice);
        input.println("(assert " + (choice ? test : not(test)) + ")");
        return choice;
    }

    public void prove(String label, String condition) {
        if (!started) throw new IllegalStateException("no transaction");
        checks++;
        if (feasible(not(condition))) {
            input.println("(assert " + not(condition) + ") (check-sat)");
            if (!read().equals("sat")) throw new IllegalStateException("counterexample lost");
            var witness = new ArrayList<String>();
            for (var x : inputs) {
                input.println("(get-value (" + x + "))");
                witness.add(read());
            }
            throw new Violation(label + " " + witness);
        }
    }

    // A host dispatch, pointer or storage key must be concrete on this path.
    // Never use a single satisfying model to specialize a symbolic value.
    long concrete(String x) {
        if (x.startsWith("#x")) return Long.parseUnsignedLong(x.substring(2), 16);
        input.println("(check-sat)");
        if (!read().equals("sat")) throw new IllegalStateException("unknown value");
        input.println("(get-value (" + x + "))");
        var model = java.util.regex.Pattern.compile("\\(\\(\\Q" + x + "\\E\\s+(#x[0-9a-f]{8}(?:[0-9a-f]{8})?)\\)\\)").matcher(read());
        if (!model.matches()) throw new IllegalStateException("unexpected Z3 bitvector response");
        String literal = model.group(1);
        if (feasible(not(eq(x, literal)))) throw new IllegalStateException("symbolic host key or pointer: " + x);
        return concrete(literal);
    }

    @Override public void close() {
        input.close();
        solver.destroyForcibly();
        try { solver.waitFor(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
    }
}
