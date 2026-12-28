// SPDX-License-Identifier: GPL-3.0-only
import java.nio.file.Path;
import java.util.List;
import linked.*;
import static linked.Ledger.*;
import static linked.Paths.*;

class Controls {
    public static void main(String[] args) throws Exception {
        Path module = Path.of(args[0]);
        long parent = 0x10000004dL, child = 0x20000004dL;
        for (String mode : List.of("abort", "catch")) {
            for (String fn : List.of("child", "returned", "trap")) {
                boolean caught = mode.equals("catch");
                if (caught && fn.equals("trap")) continue;
                Paths.verify(mode + "/" + fn, p -> {
                    Ledger l = new Ledger(p);
                    l.deploy(parent, module);
                    l.deploy(child, module);
                    Result r = l.transact(parent, mode, val(child), val(symbol(fn)));
                    long expected = caught ? 0 : fn.equals("trap") ? TRAP : 4294967299L;
                    p.prove("status", Boolean.toString(r.error() == expected && l.writes().size() == 2));
                    p.prove("state", Boolean.toString(l.storage().size() == (caught ? 1 : 0)
                        && l.storage().containsKey(new Key(parent, 1, List.of())) == caught));
                    p.prove("events", Boolean.toString(l.events().size() == (caught ? 1 : 0)
                        && (!caught || l.events().getFirst().address() == parent)));
                });
            }
        }
        Paths.verify("branch", p -> {
            Ledger l = new Ledger(p);
            l.deploy(parent, module);
            String x = p.u32();
            Result r = l.transact(parent, "fork", x);
            p.prove("zero iff success", eq(eq(x, val(0)), Boolean.toString(r.error() == 0)));
        });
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
