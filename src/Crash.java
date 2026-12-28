/** Points d'arrêt de test : CRASH_AT=<POINT> provoque un arrêt brutal (pas de finally, pas de hooks). */
final class Crash {
    static boolean is(String point) { return point.equals(System.getenv("CRASH_AT")); }

    static void at(String point) {
        if (is(point)) {
            System.err.println("CRASH @ " + point);
            System.err.flush();
            Runtime.getRuntime().halt(137);
        }
    }
}
