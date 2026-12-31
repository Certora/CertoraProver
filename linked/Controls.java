// SPDX-License-Identifier: GPL-3.0-only
package linked;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;
import linked.*;
import static linked.Ledger.*;
import static linked.Paths.*;

public class Controls {
    public static void main(String[] args) throws Exception {
        Path module = Files.createTempFile("controls", ".wasm");
        try (var bytes = Controls.class.getResourceAsStream("controls.wasm");
             var hidden = Controls.class.getResourceAsStream("private.wasm")) {
            Files.write(module, bytes.readAllBytes());
            run(module);
            Files.write(module, hidden.readAllBytes());
            reject(module, "missing memory export", "empty");
        } finally { Files.deleteIfExists(module); }
    }

    private static final long parent = 0x10000004dL, child = 0x20000004dL;

    private static void reject(Path module, String reason, String method, String... args) throws Exception {
        try {
            Paths.verify(method, p -> {
                Ledger l = new Ledger(p);
                l.deploy(parent, module);
                l.deploy(child, module);
                l.transact(parent, method, args);
                p.prove("unexpected return", "true");
            });
            throw new AssertionError("accepted " + method);
        } catch (IllegalArgumentException e) {
            if (!reason.equals(e.getMessage())) throw e;
            System.out.println("REJECTED " + method + ": " + reason);
        }
    }

    private static void run(Path module) throws Exception {
        reject(module, "reserved external method", "__foo");
        for (String mode : List.of("abort", "catch"))
            reject(module, "reserved external method", mode, val(child), val(symbol("__foo")));
        Paths.verify("memory", p -> {
            Ledger l = new Ledger(p);
            l.deploy(parent, module);
            for (long pos : List.of(65528L, 65536L, 65544L)) {
                for (long len : List.of(0L, 1L)) {
                    Result r = l.transact(parent, "range", val((pos << 32) | 4), val((len << 32) | 4));
                    p.prove("memory bounds", Boolean.toString(r.error() == (pos + 8 * len <= 65536 ? 0 : TRAP)));
                }
            }
        });
        for (String mode : List.of("abort", "catch")) {
            for (String fn : List.of("child", "returned", "trap")) {
                boolean caught = mode.equals("catch");
                if (caught && fn.equals("trap")) continue;
                Paths.verify(mode + "/" + fn, p -> {
                    Ledger l = new Ledger(p);
                    l.deploy(parent, module);
                    l.deploy(child, module);
                    Key key = new Key(child, 1, List.of());
                    l.seed(key, val(267), 5);
                    Result r = l.transact(parent, mode, val(child), val(symbol(fn)));
                    long expected = caught ? 0 : fn.equals("trap") ? TRAP : 4294967299L;
                    p.prove("status", Boolean.toString(r.error() == expected && l.writes().size() == 4
                        && l.writes().getLast().after().ttl() == 20
                        && l.writes().getLast().invocation() == 1 && l.writes().getFirst().invocation() == 0));
                    p.prove("state", Boolean.toString(l.storage().size() == (caught ? 2 : 1)
                        && l.storage().get(key).equals(new Entry(val(267), 5))
                        && (!caught || new Entry(val(11), 20).equals(l.storage().get(new Key(parent, 1, List.of()))))));
                    p.prove("events", Boolean.toString(l.events().size() == (caught ? 1 : 0)
                        && (!caught || l.events().getFirst().address() == parent)));
                });
            }
        }
        Paths.verify("handles", p -> {
            Ledger l = new Ledger(p);
            l.deploy(parent, module);
            l.deploy(child, module);
            Result r = l.transact(parent, "forward", val(child), val(symbol("handles")));
            p.prove("round trip", r.error() == 0 ? eq(r.value(), val(parent)) : "false");
        });
        reject(module, "invalid relative object", "invalid");
        reject(module, "unsupported Val body", "badVoid");
        reject(module, "invalid Val tag", "badTag");
        reject(module, "noncanonical small symbol", "padded");
        Paths.verify("canonical", p -> {
            Ledger l = new Ledger(p);
            l.deploy(parent, module);
            Result r = l.transact(parent, "canonical");
            p.prove("stored symbol", r.error() == 0 ? eq(r.value(), val(symbol("_"))) : "false");
        });
        for (String method : List.of("fork", "typed", "unwind", "again", "table", "exit"))
            checkBranches(module, method);
        rejectUnsupported(module, "unsupported", "unmodeled.unknown");
        for (String method : List.of("float", "params", "multi"))
            rejectUnsupported(module, method, "unsupported block type");
        rejectUnsupported(module, "bit", "non-Val ABI", val(4));
        rejectUnsupported(module, "host", "non-Val ABI");
    }

    private static void checkBranches(Path module, String method) throws Exception {
        for (int missing : List.of(-1, 0, 1, 2)) {
            try {
                int paths = Paths.verify(method, p -> {
                    Ledger l = new Ledger(p);
                    l.deploy(parent, module);
                    String x = p.u32(), y = p.u32();
                    String u = "(bvor (bvshl %s " + val(32) + ") " + val(4) + ")";
                    Result r = l.transact(parent, method, u.formatted(x), u.formatted(y));
                    if (r.error() != 0) throw new AssertionError("branch fixture aborted: " + r.error());
                    p.prove("branch result", eq(r.value(), "(ite " + eq(x,val(0)) + " (ite "
                        + eq(y,val(0)) + " " + val(0) + " " + val(1) + ") " + val(2) + ")"));
                    if (missing >= 0) p.prove("excluded " + missing, not(eq(r.value(), val(missing))));
                });
                if (paths != 3 || missing >= 0) throw new AssertionError("lost feasible path");
            } catch (Paths.Violation v) {
                if (!v.getMessage().startsWith("excluded " + missing + " ")) throw v;
            }
        }
    }

    private static void rejectUnsupported(Path module, String method, String reason, String... args) throws Exception {
        try {
            Paths.verify(method, p -> {
                Ledger l = new Ledger(p);
                l.deploy(parent, module);
                l.transact(parent, method, args);
                p.prove("should not run", "true");
            });
            throw new AssertionError("accepted " + method);
        } catch (UnsupportedOperationException expected) {
            if (!expected.getMessage().contains(reason)) throw expected;
            System.out.println("REJECTED " + method + ": " + reason);
        }
    }
}
