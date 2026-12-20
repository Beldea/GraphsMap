import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

/**
 * Client del canale principale (TCP).
 *
 * Invia:    LOGIN,personaggio,porta  -  MOVE,colonna,riga  -  LOGOUT (alla chiusura)
 * Riceve:   MAP  -  START,c,r,stato  -  OK / ERROR,c,r,stato
 *           (per compatibilità con le versioni precedenti del protocollo anche
 *            SUCCESS / FAIL,c,r[,stato] come risposta a MOVE e TARGET,c,r)
 *
 * I comandi vengono prima inviati in MAIUSCOLO (come da documentazione);
 * se il server non risponde al login si riprova in minuscolo (come faceva il
 * vecchio client) e lo stesso stile viene poi usato per MOVE e LOGOUT.
 */
public class Client implements AutoCloseable {

    /** Messaggio del tipo TIPO,colonna,riga[,stato] (START, OK, ERROR, SUCCESS, FAIL). */
    public static class Risposta {
        private final String tipo;
        private final int colonna;
        private final int riga;
        private final String stato;

        Risposta(String tipo, int colonna, int riga, String stato) {
            this.tipo = tipo;
            this.colonna = colonna;
            this.riga = riga;
            this.stato = stato;
        }

        public String getTipo()      { return tipo; }
        public int getColonna()      { return colonna; }
        public int getRiga()         { return riga; }
        public String getStato()     { return stato; }
        public boolean isOk()        { return tipo.equals("OK"); }
        public boolean isError()     { return tipo.equals("ERROR"); }
        /** Obiettivo raggiunto da noi. */
        public boolean isSuccess()   { return tipo.equals("SUCCESS"); }
        /** Obiettivo raggiunto da qualcun altro. */
        public boolean isFail()      { return tipo.equals("FAIL"); }

        @Override
        public String toString() {
            return tipo + "," + colonna + "," + riga + (stato.isEmpty() ? "" : "," + stato);
        }
    }

    /** Stampa ogni riga inviata (>>) e ricevuta (<<) sul canale principale. */
    private static final boolean DEBUG = true;
    private static final int TIMEOUT_CONNESSIONE_MS = 5000;
    private static final int TIMEOUT_TENTATIVO_LOGIN_MS = 5000;
    private static final int TIMEOUT_MAPPA_MS = 10000;

    private Socket socket;
    private PrintWriter out;
    private BufferedReader in;
    private boolean loggedIn;
    private boolean maiuscolo = true;

    // TARGET arrivato sul canale TCP (versioni precedenti del protocollo)
    private int[] targetTcp;

    public void start() throws IOException {
        start("192.168.4.44", 9000);
    }

    public void start(String host, int port) throws IOException {
        System.out.println("Connessione a " + host + ":" + port + " ...");
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), TIMEOUT_CONNESSIONE_MS);
        System.out.println("Connesso.");
        out = new PrintWriter(
                new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8),
                true);
        in = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    }

    /**
     * Invia LOGIN,personaggio,porta e attende la mappa (MAP).
     *
     * @param personaggio personaggio scelto (0, 1 o 2)
     * @param portaUdp    porta su cui il thread UDP è in ascolto
     */
    public DungeonMap login(int personaggio, int portaUdp) throws IOException {
        if (personaggio < 0 || personaggio > 2) {
            throw new IllegalArgumentException("Il personaggio deve essere 0, 1 o 2");
        }
        if (socket == null || socket.isClosed()) {
            throw new IllegalStateException("Connessione non avviata");
        }

        // Primo tentativo MAIUSCOLO, poi minuscolo
        String risposta = null;
        boolean risposto = false;
        for (boolean maius : new boolean[]{true, false}) {
            maiuscolo = maius;
            send(verbo("LOGIN") + "," + personaggio + "," + portaUdp);
            socket.setSoTimeout(TIMEOUT_TENTATIVO_LOGIN_MS);
            try {
                risposta = readMessage();
                risposto = true;
                break;
            } catch (SocketTimeoutException e) {
                System.out.println("Nessuna risposta a '" + verbo("LOGIN") + "' entro "
                        + TIMEOUT_TENTATIVO_LOGIN_MS / 1000 + " s."
                        + (maius ? " Riprovo in minuscolo." : ""));
            }
        }
        if (!risposto) {
            throw new IOException("Il server non risponde al login (provato LOGIN e login). "
                    + "Controlla host/porta e la console del server.");
        }
        if (risposta == null) {
            throw new IOException("Connessione chiusa dal server durante il login");
        }
        if (risposta.toUpperCase().startsWith("ERROR")) {
            throw new IOException("Errore del server: " + risposta);
        }

        String datiMappa;
        socket.setSoTimeout(TIMEOUT_MAPPA_MS);
        try {
            if (risposta.equalsIgnoreCase("MAP")) {
                // "MAP" e mappa su due righe distinte
                datiMappa = readMessage();
                if (datiMappa == null) {
                    throw new IOException("Mappa non ricevuta dopo il messaggio MAP");
                }
            } else if (risposta.toUpperCase().startsWith("MAP")) {
                // "MAP<sep>mappa" sulla stessa riga
                datiMappa = risposta.substring(3).trim();
                if (datiMappa.startsWith(",")
                        || datiMappa.startsWith(":")
                        || datiMappa.startsWith(" ")) {
                    datiMappa = datiMappa.substring(1).trim();
                }
            } else {
                throw new IOException("Risposta di login inattesa: " + risposta);
            }
        } catch (SocketTimeoutException e) {
            throw new IOException("Mappa non ricevuta dopo il messaggio MAP", e);
        } finally {
            socket.setSoTimeout(0);
        }

        if (datiMappa.isEmpty()) {
            throw new IOException("Il server ha inviato una mappa vuota");
        }

        loggedIn = true;
        return DungeonMap.parse(datiMappa);
    }

    /**
     * Attende START,colonna,riga,stato.
     * Un eventuale TARGET ricevuto prima viene memorizzato.
     */
    public Risposta readStart() throws IOException {
        while (true) {
            String msg = readMessage();
            if (msg == null) {
                throw new IOException("Connessione chiusa dal server");
            }
            if (gestisciTarget(msg)) {
                continue;
            }
            Risposta r = parseRisposta(msg);
            if (!r.getTipo().equals("START")) {
                throw new IOException("Atteso START,c,r,stato, ricevuto: " + msg);
            }
            return r;
        }
    }

    /**
     * Invia MOVE,colonna,riga e attende la risposta (OK, ERROR, oppure
     * SUCCESS / FAIL nelle versioni precedenti del protocollo).
     * ERROR non genera eccezione: porta comunque posizione e stato.
     */
    public Risposta sendMove(int colonna, int riga) throws IOException {
        if (!loggedIn) {
            throw new IllegalStateException("Effettuare il login prima di inviare comandi");
        }

        send(verbo("MOVE") + "," + colonna + "," + riga);

        while (true) {
            String msg = readMessage();
            if (msg == null) {
                throw new IOException("Connessione chiusa dal server");
            }
            if (gestisciTarget(msg)) {
                continue; // TARGET in mezzo: non è la risposta al MOVE
            }
            Risposta r = parseRisposta(msg);
            if (!r.isOk() && !r.isError() && !r.isSuccess() && !r.isFail()) {
                throw new IOException("Risposta inattesa a MOVE: " + msg);
            }
            return r;
        }
    }

    /**
     * Legge un messaggio asincrono dal canale principale aspettando al massimo
     * timeoutMs. Restituisce null se non arriva nulla. Un TARGET viene
     * memorizzato (vedi {@link #takeTcpTarget()}).
     */
    public String pollMessage(int timeoutMs) throws IOException {
        socket.setSoTimeout(timeoutMs);
        try {
            String msg = readMessage();
            if (msg == null) {
                throw new IOException("Connessione chiusa dal server");
            }
            gestisciTarget(msg);
            return msg;
        } catch (SocketTimeoutException e) {
            return null;
        } finally {
            socket.setSoTimeout(0);
        }
    }

    /** True se è arrivato un TARGET sul canale TCP non ancora preso in carico. */
    public boolean hasTcpTarget() {
        return targetTcp != null;
    }

    /** Restituisce {colonna, riga} dell'ultimo TARGET ricevuto via TCP, o null. */
    public int[] takeTcpTarget() {
        int[] t = targetTcp;
        targetTcp = null;
        return t;
    }

    private boolean gestisciTarget(String msg) {
        String[] p = msg.split(",");
        if (p.length >= 3 && p[0].trim().equalsIgnoreCase("TARGET")) {
            try {
                targetTcp = new int[]{
                        Integer.parseInt(p[1].trim()), Integer.parseInt(p[2].trim())};
                return true;
            } catch (NumberFormatException e) {
                System.out.println("TARGET non valido: " + msg);
            }
        }
        return false;
    }

    private static Risposta parseRisposta(String msg) throws IOException {
        String[] p = msg.split(",", 4);
        if (p.length < 3) {
            throw new IOException("Messaggio non valido: " + msg);
        }
        try {
            return new Risposta(
                    p[0].trim().toUpperCase(),
                    Integer.parseInt(p[1].trim()),
                    Integer.parseInt(p[2].trim()),
                    p.length > 3 ? p[3].trim() : "");
        } catch (NumberFormatException e) {
            throw new IOException("Coordinate non valide nel messaggio: " + msg, e);
        }
    }

    private String verbo(String v) {
        return maiuscolo ? v.toUpperCase() : v.toLowerCase();
    }

    public String readMessage() throws IOException {
        if (in == null) {
            throw new IllegalStateException("Connessione non avviata");
        }
        String risposta = in.readLine();
        if (DEBUG) {
            System.out.println("<< " + risposta);
        }
        return risposta == null ? null : risposta.trim();
    }

    private void send(String msg) {
        if (DEBUG) {
            System.out.println(">> " + msg);
        }
        // solo '\n' (println su Windows manderebbe '\r\n')
        out.print(msg + "\n");
        out.flush();
    }

    public void stopConnection() throws IOException {
        close();
    }

    @Override
    public void close() throws IOException {
        if (out != null && loggedIn && socket != null && !socket.isClosed()) {
            send(verbo("LOGOUT"));
        }
        loggedIn = false;

        IOException erroreChiusura = null;

        try {
            if (in != null) {
                in.close();
            }
        } catch (IOException e) {
            erroreChiusura = e;
        }

        if (out != null) {
            out.close();
        }

        try {
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        } catch (IOException e) {
            if (erroreChiusura == null) {
                erroreChiusura = e;
            }
        }

        if (erroreChiusura != null) {
            throw erroreChiusura;
        }
    }
}
