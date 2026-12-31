// SPDX-License-Identifier: GPL-3.0-only
package linked;

import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import java.nio.file.Path;
import java.util.*;
import static linked.Paths.*;

/** Direct linked execution for fixed Soroban deployments and flat vector keys. */
public final class Ledger {
    public static final long VOID = 2, TRAP = -1;
    private static final String SYMBOLS = "_0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    public record Key(long contract, int durability, List<Long> fields) {
        public Key { fields = List.copyOf(fields); }
    }
    public record Entry(String value, long ttl) {}
    public record Call(long address, String method, List<String> args, String kind, int invocation) {}
    public record Auth(long contract, long principal, List<String> scope, int invocation) {}
    public record Write(Key key, Entry before, Entry after, int depth, String operation, int invocation) {}
    public record Event(long address, List<String> topics, String data, int invocation) {}
    public record Result(long error, String value) {}
    static final class Abort extends RuntimeException {
        final long error;
        Abort(long error) { this.error = error; }
    }

    final Paths path;
    int fuel = 100_000;
    private final Map<Long,WasmModule> contracts = new HashMap<>();
    private final Map<Long,List<String>> vectors = new HashMap<>();
    private final Set<Long> authorized = new HashSet<>();
    private final Set<Long> active = new HashSet<>();
    private final Map<Key,Entry> storage = new HashMap<>();
    private final List<Event> events = new ArrayList<>();
    // Diagnostics deliberately survive a rollback, unlike observable state.
    private final List<Call> attempts = new ArrayList<>();
    private final List<Write> writes = new ArrayList<>();
    private final List<Auth> requests = new ArrayList<>();
    private final List<Event> emissions = new ArrayList<>();

    public Ledger(Paths path) { this.path = path; }
    public void deploy(long address, Path file) {
        if ((address & 255) != 77 || contracts.putIfAbsent(address, Parser.parse(file.toFile())) != null)
            throw new IllegalArgumentException("duplicate or invalid deployment");
    }
    public void authorize(long address) { authorized.add(address); }
    public void seed(Key key, String value, long ttl) { storage.put(key, new Entry(value, ttl)); }
    public Map<Key,Entry> storage() { return Map.copyOf(storage); }
    public List<Call> attempts() { return List.copyOf(attempts); }
    public List<Write> writes() { return List.copyOf(writes); }
    public List<Auth> requests() { return List.copyOf(requests); }
    public List<Event> emissions() { return List.copyOf(emissions); }
    public List<Event> events() { return List.copyOf(events); }

    public static long symbol(String name) {
        if (name.length() > 9) throw new UnsupportedOperationException("long symbol");
        long n = 0;
        for (char c : name.toCharArray()) {
            int code = SYMBOLS.indexOf(c) + 1;
            if (code == 0) throw new IllegalArgumentException("symbol character");
            n = (n << 6) | code;
        }
        return (n << 8) | 14;
    }
    static String decode(long raw) {
        if ((raw & 255) != 14) throw new UnsupportedOperationException("non-small symbol");
        String name = "";
        for (long n = raw >>> 8; n != 0; n >>>= 6) {
            if ((n & 63) == 0) throw new IllegalArgumentException("noncanonical small symbol");
            name = SYMBOLS.charAt((int)(n & 63) - 1) + name;
        }
        if (symbol(name) != raw) throw new IllegalArgumentException("malformed symbol");
        return name;
    }

    public Result transact(long address, String method, String... args) {
        path.start();
        try { return new Result(0, invoke(address, method, List.of(args), "root")); }
        catch (Abort abort) { return new Result(abort.error, null); }
    }

    private String invoke(long address, String method, List<String> args, String kind) {
        if (method.startsWith("__")) throw new IllegalArgumentException("reserved external method");
        if (active.size() >= 32 || !active.add(address)) throw new UnsupportedOperationException("depth or reentry");
        var before = Map.copyOf(storage);
        int eventCount = events.size();
        int invocation = attempts.size();
        attempts.add(new Call(address, method, args, kind, invocation));
        try {
            String result = new Frame(contracts.get(address), this, address, invocation).invoke(method, args);
            // A returned Error Val also fails the invocation. It must not
            // commit the callee's writes before a parent catches that error.
            if (path.branch(eq("(bvand " + result + " " + val(255) + ")", val(3)))) {
                long error = path.concrete(result);
                if ((int)error != 3) throw new UnsupportedOperationException("non-contract error");
                throw new Abort(error);
            }
            return result;
        } catch (Abort abort) {
            storage.clear();
            storage.putAll(before);
            events.subList(eventCount, events.size()).clear();
            throw abort;
        } finally { active.remove(address); }
    }

    private List<String> vector(String id) {
        return Objects.requireNonNull(vectors.get(path.concrete(id)), "invalid vector handle");
    }
    private long u32(String raw) {
        long x = path.concrete(raw);
        if ((int)x != 4) throw new IllegalArgumentException("invalid u32");
        return x >>> 32;
    }
    private Key key(Frame frame, String v, String d) {
        long durability = path.concrete(d);
        if (durability < 0 || durability > 2) throw new IllegalArgumentException("durability");
        var fields = vector(v).stream().map(path::concrete).toList();
        for (long x : fields) {
            if ((x & 255) == 14) decode(x);
            else if ((x & 255) != 77) throw new UnsupportedOperationException("key field");
        }
        return new Key(frame.address, (int)durability, fields);
    }

    String host(Frame frame, String name, List<String> args) {
        int arity = switch (name) {
            case "x.7" -> 0;
            case "x.5", "a.0" -> 1;
            case "v.g", "x.1", "a._", "l.0", "l.1", "l.2" -> 2;
            case "d._", "d.0", "l._" -> 3;
            case "l.7" -> 4;
            default -> throw new UnsupportedOperationException("unmodeled import " + name);
        };
        if (args.size() != arity) throw new IllegalArgumentException("host arity " + name);
        if (name.equals("x.7")) return val(frame.address);
        String a = args.getFirst();
        switch (name) {
            case "x.5" -> {
                long error = path.concrete(a);
                if ((int)error != 3) throw new UnsupportedOperationException("non-contract error");
                throw new Abort(error);
            }
            case "d._", "d.0" -> {
                try { return invoke(path.concrete(a), decode(path.concrete(args.get(1))), vector(args.get(2)), name); }
                catch (Abort failure) {
                    if (name.equals("d._")) throw failure;
                    if (failure.error == TRAP) throw new UnsupportedOperationException("catching VM traps");
                    return val(failure.error);
                }
            }
            case "v.g" -> {
                long offset = u32(a), length = u32(args.get(1));
                if (length > 1024) throw new UnsupportedOperationException("vector bound");
                frame.checkHostRange(offset, length * 8);
                var items = new ArrayList<String>();
                for (int i = 0; i < length; i++) items.add(frame.absolute(frame.load(offset + 8L*i)));
                long id = ((vectors.size() + 1L) << 32) | 75;
                vectors.put(id, List.copyOf(items));
                return val(id);
            }
            case "x.1" -> {
                Event event = new Event(frame.address, vector(a), args.get(1), frame.invocation);
                events.add(event);
                emissions.add(event);
            }
            case "a.0", "a._" -> {
                requests.add(new Auth(frame.address, path.concrete(a), arity == 2 ? vector(args.get(1)) : null,
                        frame.invocation));
                if (!authorized.contains(path.concrete(a))) throw new Abort(TRAP);
            }
            default -> {
                Key k = key(frame, a, args.get(name.equals("l._") ? 2 : 1));
                Entry old = storage.get(k);
                switch (name) {
                    case "l.0" -> { return val(old == null ? 0 : 1); }
                    case "l.1" -> {
                        if (old == null) throw new Abort(TRAP);
                        return old.value;
                    }
                    case "l._" -> {
                        storage.put(k, new Entry(args.get(1), old == null ? 1 : old.ttl));
                    }
                    case "l.2" -> storage.remove(k);
                    case "l.7" -> {
                        long threshold = u32(args.get(2)), target = u32(args.get(3));
                        if (old == null || threshold > target || k.durability == 2) throw new Abort(TRAP);
                        if (old.ttl <= threshold && target > old.ttl) storage.put(k, new Entry(old.value, target));
                    }
                    default -> throw new AssertionError(name);
                }
                writes.add(new Write(k, old, storage.get(k), active.size(), name, frame.invocation));
            }
        }
        return val(VOID);
    }
}
