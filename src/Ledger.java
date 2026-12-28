import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Registre des comptes + journal durable.
 * Règle de reprise : le journal est écrit ET synchronisé sur disque (fsync) AVANT toute réponse.
 * Au démarrage, on rejoue les lignes complètes (terminées par |#END) ; une ligne tronquée est ignorée.
 * Format d'une ligne : id|from|to|amount|timestampMs|reponse|#END
 */
final class Ledger {
    record Entry(String id, String from, String to, long amount, long ts, String response) {
        boolean isEffect() { return response.startsWith("OK|TX|"); }
        String toLine() { return id + "|" + from + "|" + to + "|" + amount + "|" + ts + "|" + response + "|#END\n"; }
    }

    private final Map<String, Long> bal = new LinkedHashMap<>();
    private final Map<String, Entry> done = new HashMap<>();   // id -> résultat enregistré
    private final FileChannel journal;
    final int replayed;

    Ledger(Path file, Map<String, Long> initial) throws IOException {
        bal.putAll(initial);
        int n = 0;
        long keep = 0;
        if (Files.exists(file)) {
            byte[] raw = Files.readAllBytes(file);
            int last = -1;
            for (int i = raw.length - 1; i >= 0; i--) if (raw[i] == '\n') { last = i; break; }
            keep = last + 1;                                    // tout ce qui suit le dernier LF est une écriture interrompue
            String complete = new String(raw, 0, (int) keep, UTF_8);
            for (String line : complete.split("\n")) {
                Entry e = parse(line);
                if (e != null) { apply(e); n++; }
            }
        }
        replayed = n;
        journal = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
        if (Files.size(file) > keep) journal.truncate(keep);    // retire la ligne tronquée pour ne pas la souder à la suivante
    }

    private static Entry parse(String line) {
        if (!line.endsWith("|#END")) return null;
        String[] p = line.substring(0, line.length() - 5).split("\\|", 6);
        if (p.length != 6) return null;
        try { return new Entry(p[0], p[1], p[2], Long.parseLong(p[3]), Long.parseLong(p[4]), p[5]); }
        catch (NumberFormatException ex) { return null; }
    }

    private void apply(Entry e) {
        done.put(e.id(), e);
        if (e.isEffect()) {
            bal.merge(e.from(), -e.amount(), Long::sum);
            bal.merge(e.to(), e.amount(), Long::sum);
        }
    }

    private void append(Entry e) throws IOException {
        byte[] b = e.toLine().getBytes(UTF_8);
        if (Crash.is("TORN_WRITE")) {                           // simule une écriture coupée en plein milieu
            journal.write(ByteBuffer.wrap(b, 0, b.length / 2));
            journal.force(true);
            Crash.at("TORN_WRITE");
        }
        ByteBuffer bb = ByteBuffer.wrap(b);
        while (bb.hasRemaining()) journal.write(bb);
        journal.force(true);                                    // fsync : durable avant la réponse
    }

    /** Atomique : test d'unicité + décision + journal + modification des soldes sous le même verrou. */
    synchronized String transfer(String id, String from, String to, long amt) throws IOException {
        Entry old = done.get(id);
        if (old != null) {
            boolean same = old.from().equals(from) && old.to().equals(to) && old.amount() == amt;
            return same ? old.response() : "ERR|ID_COLLISION";  // relance identique -> résultat enregistré, sans nouvel effet
        }
        String resp;
        if (!bal.containsKey(from) || !bal.containsKey(to)) resp = "ERR|UNKNOWN_ACCOUNT";
        else if (from.equals(to))                           resp = "ERR|SAME_ACCOUNT";
        else if (amt <= 0)                                  resp = "ERR|BAD_AMOUNT";
        else if (bal.get(from) < amt)                       resp = "ERR|INSUFFICIENT_FUNDS";
        else resp = "OK|TX|" + id + "|" + from + "=" + (bal.get(from) - amt) + "|" + to + "=" + (bal.get(to) + amt);

        Entry e = new Entry(id, from, to, amt, System.currentTimeMillis(), resp);
        Crash.at("BEFORE_JOURNAL");   // point d'arrêt 1 : rien d'enregistré
        append(e);
        Crash.at("MID_APPLY");        // point d'arrêt 2 : journal écrit, mémoire pas encore à jour
        apply(e);
        Crash.at("AFTER_JOURNAL");    // point d'arrêt 3 : enregistré et appliqué, AVANT la réponse
        return resp;
    }

    synchronized long balance(String a) { return bal.getOrDefault(a, -1L); }
    synchronized Map<String, Long> snapshot() { return new LinkedHashMap<>(bal); }
}
