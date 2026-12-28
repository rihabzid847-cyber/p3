import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Contrôleur INDEPENDANT : ne dépend d'aucune classe du serveur.
 * Entrées : LOGDIR/journal.log, requests.log, state.txt.   Usage : java Controller [dossier] [A=100,B=50]
 */
public final class Controller {
    record J(int line, String id, String from, String to, long amt, long ts, String resp) {
        boolean effect() { return resp.startsWith("OK|TX|"); }
    }
    record R(long t, String id, String from, String to, long amt, String resp) {
        boolean replied() { return !(resp.equals("NO_REPLY") || resp.equals("CONNECT_FAIL")); }
        boolean same(J j) { return id.equals(j.id()) && from.equals(j.from()) && to.equals(j.to()) && amt == j.amt(); }
    }

    static Map<String, Long> kv(String s, String sep) {
        Map<String, Long> m = new LinkedHashMap<>();
        for (String t : s.trim().split(sep)) { if (t.isBlank()) continue; String[] p = t.split("="); m.put(p[0], Long.parseLong(p[1])); }
        return m;
    }

    static List<String> lines(Path p) throws IOException { return Files.exists(p) ? Files.readAllLines(p, UTF_8) : List.of(); }

    public static void main(String[] a) throws Exception {
        Path dir = Path.of(a.length > 0 ? a[0] : "logs");
        Map<String, Long> init = kv(a.length > 1 ? a[1] : "A=100,B=50", ",");
        List<String> bad = new ArrayList<>();

        // --- lecture du journal ---
        List<J> journal = new ArrayList<>();
        List<String> jl = lines(dir.resolve("journal.log"));
        for (int i = 0; i < jl.size(); i++) {
            String l = jl.get(i);
            if (!l.endsWith("|#END")) { System.out.println("note : journal ligne " + (i + 1) + " sans #END, ignorée (écriture interrompue)"); continue; }
            String[] p = l.substring(0, l.length() - 5).split("\\|", 6);
            journal.add(new J(i + 1, p[0], p[1], p[2], Long.parseLong(p[3]), Long.parseLong(p[4]), p[5]));
        }
        // --- lecture de l'historique des demandes (seules les TX comptent) ---
        List<R> reqs = new ArrayList<>();
        for (String l : lines(dir.resolve("requests.log"))) {
            String[] f = l.split("\t", -1);
            if (f.length != 3) continue;
            String[] p = f[1].split("\\|", -1);
            if (p.length == 5 && p[0].equals("TX")) {
                try { reqs.add(new R(Long.parseLong(f[0]), p[1], p[2], p[3], Long.parseLong(p[4]), f[2])); }
                catch (NumberFormatException ignored) {}
            }
        }
        reqs.sort(Comparator.comparingLong(R::t));
        Map<String, Long> state = Files.exists(dir.resolve("state.txt")) ? kv(Files.readString(dir.resolve("state.txt")), "\\s+") : null;
        if (state == null) bad.add("state.txt absent");

        // 1. unicité : un identifiant n'apparaît qu'une fois dans le journal
        Map<String, J> byId = new LinkedHashMap<>();
        for (J j : journal) {
            J prev = byId.put(j.id(), j);
            if (prev != null) bad.add("DOUBLE ENREGISTREMENT de " + j.id() + " (lignes " + prev.line() + " et " + j.line() + ")");
        }
        // 2. rattachement : chaque effet correspond à une demande du client
        for (J j : journal)
            if (j.effect() && reqs.stream().noneMatch(r -> r.same(j)))
                bad.add("EFFET SANS DEMANDE : ligne " + j.line() + " (" + j.id() + ")");
        // 3. cohérence des réponses reçues par le client
        for (R r : reqs) {
            J j = byId.get(r.id());
            if (j == null) { if (r.resp().startsWith("OK|TX|")) bad.add("SUCCES SANS EFFET : " + r.id() + " a reçu " + r.resp()); continue; }
            if (!r.replied()) continue;
            if (r.same(j)) { if (!r.resp().equals(j.resp())) bad.add("REPONSE DIFFERENTE du journal pour " + r.id() + " : " + r.resp()); }
            else if (!r.resp().equals("ERR|ID_COLLISION")) bad.add("COLLISION NON REFUSEE : " + r.id() + " reçu " + r.resp());
        }
        // 4. soldes recalculés = soldes du serveur ; jamais négatifs
        Map<String, Long> calc = new LinkedHashMap<>(init);
        for (J j : journal) if (j.effect()) { calc.merge(j.from(), -j.amt(), Long::sum); calc.merge(j.to(), j.amt(), Long::sum); }
        if (state != null) {
            Set<String> keys = new TreeSet<>(calc.keySet()); keys.addAll(state.keySet());
            for (String k : keys) if (!Objects.equals(calc.get(k), state.get(k))) bad.add("SOLDE " + k + " : recalculé=" + calc.get(k) + " serveur=" + state.get(k));
            state.forEach((k, v) -> { if (v < 0) bad.add("SOLDE NEGATIF " + k + "=" + v); });
        }
        // 5. conservation du total
        long t0 = init.values().stream().mapToLong(Long::longValue).sum();
        long t1 = state == null ? -1 : state.values().stream().mapToLong(Long::longValue).sum();
        if (t0 != t1) bad.add("TOTAL NON CONSERVE : " + t0 + " -> " + t1);

        // --- rapport par identifiant ---
        Map<String, List<R>> attempts = new LinkedHashMap<>();
        for (R r : reqs) attempts.computeIfAbsent(r.id(), k -> new ArrayList<>()).add(r);
        System.out.println("=== CONTROLEUR INDEPENDANT (" + dir + ") ===");
        for (var en : attempts.entrySet()) {
            J j = byId.get(en.getKey());
            List<R> at = en.getValue();
            System.out.println(en.getKey() + " : " + (j == null ? "aucune ligne de journal"
                    : "journal ligne " + j.line() + " ts=" + j.ts() + " -> " + j.resp()));
            for (int i = 0; i < at.size(); i++)
                System.out.printf("   tentative %d  t=%d  %s->%s %d  réponse=%s%n", i + 1, at.get(i).t(),
                        at.get(i).from(), at.get(i).to(), at.get(i).amt(), at.get(i).resp());
            if (at.size() >= 2) {
                boolean before = j != null && j.ts() < at.get(1).t();
                System.out.println("   AVANT la relance : " + (before ? "effet DEJA enregistré" : "RIEN d'enregistré")
                        + (at.get(0).replied() ? "" : " (alors que le client n'a reçu aucune réponse)"));
            }
            long n = journal.stream().filter(x -> x.id().equals(en.getKey()) && x.effect()).count();
            System.out.println("   APRES : " + n + " effet(s) dans le journal");
        }
        System.out.println("Soldes recalculés : " + calc + " | serveur : " + state);
        System.out.println("Total : " + t0 + " -> " + t1);
        if (bad.isEmpty()) System.out.println("VERDICT : COHERENT (débits uniques, soldes exacts, total conservé)");
        else { bad.forEach(b -> System.out.println("ANOMALIE : " + b)); System.out.println("VERDICT : INCOHERENT"); }
        System.exit(bad.isEmpty() ? 0 : 1);
    }
}
