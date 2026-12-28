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
        try (var bytes = Controls.class.getResourceAsStream("controls.wasm")) {
            Files.write(module, bytes.readAllBytes());
            run(module);
        } finally { Files.deleteIfExists(module); }
    }

    private static void run(Path module) throws Exception {
        long parent = 0x10000004dL, child = 0x20000004dL;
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
                        && l.writes().getLast().after().ttl() == 20));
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
            p.prove("round trip", eq(r.value(), val(parent)));
        });
        try {
            Paths.verify("invalid", p -> {
                Ledger l = new Ledger(p);
                l.deploy(parent, module);
                l.transact(parent, "invalid");
                p.prove("invalid accepted", "true");
            });
            throw new AssertionError("absolute handle accepted");
        } catch (IllegalArgumentException e) {
            if (!e.getMessage().equals("invalid relative object")) throw e;
        }
        for (int missing : List.of(-1, 0, 1, 2)) {
            try {
                int paths = Paths.verify("branch", p -> {
                    Ledger l = new Ledger(p);
                    l.deploy(parent, module);
                    String x = p.u32(), y = p.u32();
                    String u = "(bvor (bvshl %s " + val(32) + ") " + val(4) + ")";
                    Result r = l.transact(parent, "fork", u.formatted(x), u.formatted(y));
                    p.prove("branch result", eq(r.value(), "(ite " + eq(x,val(0)) + " (ite "
                        + eq(y,val(0)) + " " + val(0) + " " + val(1) + ") " + val(2) + ")"));
                    if (missing >= 0) p.prove("excluded " + missing, not(eq(r.value(), val(missing))));
                });
                if (paths != 3 || missing >= 0) throw new AssertionError("lost feasible path");
            } catch (Paths.Violation v) {
                if (!v.getMessage().startsWith("excluded " + missing + " ")) throw v;
            }
        }
        try {
            Paths.verify("unknown", p -> {
                Ledger l = new Ledger(p);
                l.deploy(parent, module);
                l.transact(parent, "unsupported");
                p.prove("should not run", "true");
            });
            throw new AssertionError("unknown import accepted");
        } catch (UnsupportedOperationException expected) {
            if (!expected.getMessage().contains("unmodeled.unknown")) throw expected;
            System.out.println("REJECTED unsupported import");
        }
    }
}
