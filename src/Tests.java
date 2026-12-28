import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Tests automatisés sans framework : java -cp out Tests */
public final class Tests {
    static int ok = 0, ko = 0;
    static void check(boolean c, String m) { if (c) ok++; else ko++; System.out.println((c ? "PASS " : "FAIL ") + m); }

    static Map<String, Long> init() { Map<String, Long> m = new LinkedHashMap<>(); m.put("A", 100L); m.put("B", 50L); return m; }

    public static void main(String[] x) throws Exception {
        Path d = Files.createTempDirectory("p3test"), j = d.resolve("j1.log");
        Ledger L = new Ledger(j, init());
        String r1 = L.transfer("TX_ORION_927", "A", "B", 30);
        check(r1.equals("OK|TX|TX_ORION_927|A=70|B=80"), "premier virement : A=70 B=80");
        check(L.transfer("TX_ORION_927", "A", "B", 30).equals(r1) && L.balance("A") == 70, "relance identique : même réponse, un seul débit");
        check(L.transfer("TX_ORION_927", "A", "B", 35).equals("ERR|ID_COLLISION") && L.balance("A") == 70, "même id, montant 35 : ID_COLLISION");
        check(L.transfer("TX_ORION_927", "A", "C", 30).equals("ERR|ID_COLLISION"), "même id, autre destinataire : ID_COLLISION");

        Ledger L2 = new Ledger(j, init());
        check(L2.balance("A") == 70 && L2.balance("B") == 80 && L2.replayed == 1, "redémarrage : le rejeu reconstruit les soldes");
        check(L2.transfer("TX_ORION_927", "A", "B", 30).equals(r1) && L2.balance("A") == 70, "relance après redémarrage : sans second débit");

        Files.writeString(j, "TX_TORN|A|B|10|123|OK|TX|TX_TORN|A=60|B=90", StandardOpenOption.APPEND);   // sans LF ni #END
        Ledger L3 = new Ledger(j, init());
        check(L3.balance("A") == 70, "ligne de journal tronquée ignorée");
        L3.transfer("TX_NEXT", "A", "B", 5);
        Ledger L4 = new Ledger(j, init());
        check(L4.balance("A") == 65 && L4.balance("B") == 85, "écriture après ligne tronquée : pas de ligne soudée");

        check(L4.transfer("X1", "A", "B", -10).equals("ERR|BAD_AMOUNT"), "montant négatif refusé");
        check(L4.transfer("X2", "A", "Z", 1).equals("ERR|UNKNOWN_ACCOUNT"), "compte inconnu refusé");
        String f = L4.transfer("X3", "A", "B", 1000);
        check(f.equals("ERR|INSUFFICIENT_FUNDS") && L4.balance("A") == 65 && L4.transfer("X3", "A", "B", 1000).equals(f), "fonds insuffisants : aucun effet, refus rejoué à l'identique");
        check(ServerP3.process("TX|a|A|B", L4).equals("ERR|MALFORMED") && ServerP3.process("TX|a|A|B|1|2", L4).equals("ERR|MALFORMED")
                && ServerP3.process("TX|a|A|B|1\r", L4).equals("ERR|MALFORMED"), "champ manquant / en trop / CR : MALFORMED");

        // concurrence 1 : même identifiant depuis 12 threads
        Ledger C = new Ledger(d.resolve("j2.log"), init());
        ExecutorService ex = Executors.newFixedThreadPool(12);
        List<Callable<String>> same = new ArrayList<>();
        for (int i = 0; i < 12; i++) same.add(() -> C.transfer("TX_CONC", "A", "B", 10));
        Set<String> answers = new HashSet<>();
        for (Future<String> fu : ex.invokeAll(same)) answers.add(fu.get());
        check(answers.size() == 1 && C.balance("A") == 90 && C.balance("B") == 60, "12 threads, même id : un seul effet (A=90 B=60)");

        // concurrence 2 : 12 demandes distinctes de 30 sur un solde de 100
        for (int round = 0; round < 20; round++) {
            Ledger O = new Ledger(d.resolve("o" + round + ".log"), init());
            List<Callable<String>> many = new ArrayList<>();
            for (int i = 0; i < 12; i++) { final int n = i; many.add(() -> O.transfer("T" + n, "A", "B", 30)); }
            int accepted = 0;
            for (Future<String> fu : ex.invokeAll(many)) if (fu.get().startsWith("OK|TX|")) accepted++;
            boolean good = accepted == 3 && O.balance("A") == 10 && O.balance("B") == 140;
            Ledger O2 = new Ledger(d.resolve("o" + round + ".log"), init());
            good &= O2.balance("A") == 10 && O2.balance("B") == 140;
            if (!good) { check(false, "surdébit concurrent, tour " + round); }
            else if (round == 19) check(true, "20 tours de 12 virements concurrents : 3 acceptés, solde jamais négatif, rejeu identique");
        }
        ex.shutdown();
        System.out.println(ok + " réussis, " + ko + " échecs");
        System.exit(ko == 0 ? 0 : 1);
    }
}
