import java.io.*;
import java.net.*;
import java.nio.file.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Client de test : une connexion par requête, historique dans LOGDIR/requests.log (t<TAB>requête<TAB>réponse). */
public final class TestClient {
    static final Object LOCK = new Object();

    static String send(Path dir, String line, int timeoutMs) {
        long t = System.currentTimeMillis();
        String resp;
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), 6300), 1000);
            s.setSoTimeout(timeoutMs);
            s.getOutputStream().write((line + "\n").getBytes(UTF_8));
            s.getOutputStream().flush();
            String r = new BufferedReader(new InputStreamReader(s.getInputStream(), UTF_8)).readLine();
            resp = r == null ? "NO_REPLY" : r;                  // connexion coupée sans réponse
        } catch (ConnectException e) { resp = "CONNECT_FAIL";   // la requête n'a jamais atteint le serveur
        } catch (IOException e) { resp = "NO_REPLY"; }          // timeout ou reset
        try {
            Files.createDirectories(dir);
            synchronized (LOCK) {
                Files.writeString(dir.resolve("requests.log"), t + "\t" + line + "\t" + resp + "\n", UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        } catch (IOException ignored) {}
        return resp;
    }

    public static void main(String[] args) {
        String d = System.getenv("LOGDIR");
        Path dir = Path.of(d == null || d.isEmpty() ? "logs" : d);
        for (String line : args) System.out.println(line + "  ->  " + send(dir, line, 2000));
    }
}
