import java.io.IOException;
import java.net.BindException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.Random;

/**
 * Thread con socket UDP in ascolto su una porta tra 6500 e 6600.
 *
 * Comandi riconosciuti:
 *   TARGET,colonna,riga   nuovo obiettivo
 *   SUCCESS,punti,stato   obiettivo raggiunto
 *   DAMAGE,punti,stato    danno subito
 *   DIE                   il personaggio è morto
 *
 * Il thread aggiorna lo stato condiviso con il thread principale (MapClient).
 */
public class UDPCharacter extends Thread {

    public static final int PORTA_MIN = 6500;
    public static final int PORTA_MAX = 6600;

    private final DatagramSocket socket;
    private final int porta;
    private final byte[] buf = new byte[256];
    private volatile boolean running = true;

    private final Object lock = new Object();
    // protetti da lock
    private int[] targetPendente;      // {colonna, riga}
    private boolean obiettivoRaggiunto;
    private boolean morto;

    private volatile int punti;
    private volatile String stato = "";

    /**
     * Apre il socket UDP sulla prima porta libera tra 6500 e 6600
     * (si parte da una porta casuale dell'intervallo).
     */
    public UDPCharacter() throws SocketException {
        int n = PORTA_MAX - PORTA_MIN + 1;
        int inizio = new Random().nextInt(n);

        DatagramSocket s = null;
        int scelta = -1;
        for (int i = 0; i < n && s == null; i++) {
            int candidata = PORTA_MIN + (inizio + i) % n;
            try {
                s = new DatagramSocket(candidata);
                scelta = candidata;
            } catch (BindException e) {
                // porta occupata: provo la successiva
            }
        }
        if (s == null) {
            throw new SocketException("Nessuna porta UDP libera tra "
                    + PORTA_MIN + " e " + PORTA_MAX);
        }
        this.socket = s;
        this.porta = scelta;
        setDaemon(true);
    }

    public int getPort() {
        return porta;
    }

    @Override
    public void run() {
        while (running) {
            try {
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                socket.receive(packet);

                String ricevuto = new String(packet.getData(), 0,
                        packet.getLength(), StandardCharsets.UTF_8).trim();
                gestisci(ricevuto);

            } catch (IOException ioe) {
                // socket chiuso da shutdown() oppure errore di rete
                running = false;
            }
        }

        // sblocca chi sta aspettando un target
        synchronized (lock) {
            lock.notifyAll();
        }
    }

    private void gestisci(String msg) {
        if (msg.isEmpty()) {
            return;
        }
        String[] p = msg.split(",");
        String comando = p[0].trim().toUpperCase();

        try {
            switch (comando) {
                case "TARGET": {
                    if (p.length < 3) throw new IllegalArgumentException("parametri mancanti");
                    int colonna = Integer.parseInt(p[1].trim());
                    int riga = Integer.parseInt(p[2].trim());
                    System.out.println("[UDP] TARGET " + colonna + "," + riga);
                    synchronized (lock) {
                        targetPendente = new int[]{colonna, riga};
                        lock.notifyAll();
                    }
                    break;
                }
                case "SUCCESS": {
                    if (p.length < 3) throw new IllegalArgumentException("parametri mancanti");
                    punti = Integer.parseInt(p[1].trim());
                    stato = p[2].trim();
                    System.out.println("[UDP] SUCCESS punti=" + punti + " stato=" + stato);
                    synchronized (lock) {
                        obiettivoRaggiunto = true;
                        lock.notifyAll();
                    }
                    break;
                }
                case "DAMAGE": {
                    if (p.length < 3) throw new IllegalArgumentException("parametri mancanti");
                    punti = Integer.parseInt(p[1].trim());
                    stato = p[2].trim();
                    System.out.println("[UDP] DAMAGE punti=" + punti + " stato=" + stato);
                    break;
                }
                case "DIE": {
                    System.out.println("[UDP] DIE: il personaggio è morto");
                    synchronized (lock) {
                        morto = true;
                        lock.notifyAll();
                    }
                    running = false;
                    socket.close();
                    break;
                }
                default:
                    System.out.println("[UDP] Comando sconosciuto: " + msg);
            }
        } catch (RuntimeException e) {
            System.out.println("[UDP] Messaggio non valido '" + msg + "': " + e.getMessage());
        }
    }

    /**
     * Attende al massimo timeoutMs che arrivi un TARGET.
     * Restituisce true se un target è pronto (da prendere con {@link #takeTarget()}).
     */
    public boolean awaitTarget(long timeoutMs) throws InterruptedException {
        synchronized (lock) {
            if (targetPendente == null && !morto && running) {
                lock.wait(timeoutMs);
            }
            return targetPendente != null && !morto;
        }
    }

    /** Prende in carico il target pendente ({colonna, riga}), o null se non c'è. */
    public int[] takeTarget() {
        synchronized (lock) {
            int[] t = targetPendente;
            targetPendente = null;
            if (t != null) {
                obiettivoRaggiunto = false;
            }
            return t;
        }
    }

    /** Un target arrivato per altra via (es. TCP) viene trattato come uno UDP. */
    public void impostaTarget(int colonna, int riga) {
        synchronized (lock) {
            targetPendente = new int[]{colonna, riga};
            lock.notifyAll();
        }
    }

    /** True se è arrivato un nuovo TARGET non ancora preso in carico. */
    public boolean hasPendingTarget() {
        synchronized (lock) {
            return targetPendente != null;
        }
    }

    /** True se è arrivato SUCCESS per l'obiettivo corrente. */
    public boolean isObiettivoRaggiunto() {
        synchronized (lock) {
            return obiettivoRaggiunto;
        }
    }

    public boolean isDead() {
        synchronized (lock) {
            return morto;
        }
    }

    public int getPunti()    { return punti; }
    public String getStato() { return stato; }

    /** Ferma il thread chiudendo il socket (sblocca receive()). */
    public void shutdown() {
        running = false;
        socket.close();
        synchronized (lock) {
            lock.notifyAll();
        }
    }
}
