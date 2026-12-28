import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Mini-banque TCP (port 6300, boucle locale uniquement). Une requête = une ligne UTF-8 terminée par LF. */
public final class ServerP3 {
    static final int PORT = 6300, MAX_LINE = 512;
    static final Pattern ID  = Pattern.compile("[A-Za-z0-9_]{1,40}");
    static final Pattern ACC = Pattern.compile("[A-Za-z0-9]{1,16}");
    static final Pattern AMT = Pattern.compile("-?[0-9]{1,12}");
    static final Object STATE_LOCK = new Object(), LOG_LOCK = new Object();
    static Path dir;

    public static void main(String[] args) throws Exception {
        String d = System.getenv("LOGDIR");
        dir = Path.of(d == null || d.isEmpty() ? "logs" : d);
        Files.createDirectories(dir);
        Ledger ledger = new Ledger(dir.resolve("journal.log"), initial());
        writeState(ledger);
        System.out.println("READY port=" + PORT + " journal_rejoue=" + ledger.replayed + " soldes=" + ledger.snapshot());

        ThreadPoolExecutor pool = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(8), new ThreadPoolExecutor.AbortPolicy());
        try (ServerSocket ss = new ServerSocket(PORT, 50, InetAddress.getLoopbackAddress())) {
            while (true) {
                Socket s = ss.accept();
                try { pool.execute(() -> handle(s, ledger)); }
                catch (RejectedExecutionException e) {          // file pleine : refus propre
                    try (s) { s.getOutputStream().write("ERR|BUSY\n".getBytes(UTF_8)); } catch (IOException ignored) {}
                }
            }
        }
    }

    static Map<String, Long> initial() {
        String s = System.getenv("INITIAL");
        if (s == null || s.isEmpty()) s = "A=100,B=50";
        Map<String, Long> m = new LinkedHashMap<>();
        for (String t : s.split(",")) { String[] p = t.split("="); m.put(p[0], Long.parseLong(p[1])); }
        return m;
    }

    static void handle(Socket s, Ledger ledger) {
        try (s) {
            s.setSoTimeout(5000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            String line;
            while ((line = readLine(in)) != null) {
                log("IN  " + line);
                String resp = process(line, ledger);
                writeState(ledger);                              // état exposé au contrôleur avant la réponse
                log("OUT " + resp);
                out.write((resp + "\n").getBytes(UTF_8));
                out.flush();
            }
        } catch (IOException e) { /* timeout, connexion coupée, ligne trop longue, UTF-8 invalide */ }
    }

    /** Lecture bornée : 512 octets max, UTF-8 strict. null si EOF avant LF (requête incomplète ignorée). */
    static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                CharsetDecoder dec = UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
                return dec.decode(ByteBuffer.wrap(buf.toByteArray())).toString();
            }
            if (buf.size() >= MAX_LINE) throw new IOException("ligne trop longue");
            buf.write(b);
        }
        return null;
    }

    /** parser -> valider -> exécuter -> répondre */
    static String process(String line, Ledger ledger) throws IOException {
        String[] p = line.split("\\|", -1);
        switch (p[0]) {
            case "BAL":
                if (p.length == 2 && ACC.matcher(p[1]).matches()) {
                    long b = ledger.balance(p[1]);
                    return b < 0 ? "ERR|UNKNOWN_ACCOUNT" : "OK|BAL|" + p[1] + "|" + b;
                }
                break;
            case "TX":
                if (p.length == 5 && ID.matcher(p[1]).matches() && ACC.matcher(p[2]).matches()
                        && ACC.matcher(p[3]).matches() && AMT.matcher(p[4]).matches())
                    return ledger.transfer(p[1], p[2], p[3], Long.parseLong(p[4]));
                break;
            case "DUMP":
                if (p.length == 1) {
                    StringBuilder sb = new StringBuilder("OK|DUMP");
                    ledger.snapshot().forEach((k, v) -> sb.append('|').append(k).append('=').append(v));
                    return sb.toString();
                }
                break;
            default:
        }
        return "ERR|MALFORMED";
    }

    static void writeState(Ledger ledger) throws IOException {
        synchronized (STATE_LOCK) {
            StringBuilder sb = new StringBuilder();
            ledger.snapshot().forEach((k, v) -> sb.append(k).append('=').append(v).append('\n'));
            Path tmp = dir.resolve("state.tmp");
            Files.writeString(tmp, sb.toString(), UTF_8);
            Files.move(tmp, dir.resolve("state.txt"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
    }

    static void log(String msg) {
        synchronized (LOG_LOCK) {
            try { Files.writeString(dir.resolve("server_in.log"), System.currentTimeMillis() + " " + msg + "\n", UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND); } catch (IOException ignored) {}
        }
    }
}
