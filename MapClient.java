import java.io.IOException;
import java.util.List;
import java.util.Random;

public class MapClient {

    private static final String HOST = "127.0.0.1";
    private static final int PORTA = 9000;

    private static final int PAUSA_MS = 500;
    private static final int MAX_ERRORI_CONSECUTIVI = 3;

    public static void main(String[] args) throws IOException {

        int personaggio = new Random().nextInt(3);

        // 1. Thread UDP in ascolto su una porta tra 6500 e 6600
        UDPCharacter udp = new UDPCharacter();
        udp.start();
        System.out.println("UDP in ascolto sulla porta " + udp.getPort());

        try (Client client = new Client()) {

            // 2. Connessione e LOGIN,personaggio,porta
            client.start(HOST, PORTA);
            DungeonMap mappa = client.login(personaggio, udp.getPort());

            System.out.println("Personaggio " + personaggio + " collegato.");
            System.out.println("Mappa ricevuta:");
            System.out.println(mappa);

            if (mappa.getNodes().isEmpty()) {
                throw new IllegalStateException("La mappa non contiene nodi");
            }

            // 3. START,colonna,riga,stato
            Client.Risposta start = client.readStart();
            String posizione = NodeMap.buildId(start.getRiga(), start.getColonna());
            String stato = start.getStato();

            if (!mappa.containsNode(posizione)) {
                throw new IOException(
                        "Posizione iniziale non presente nella mappa: " + posizione);
            }
            System.out.println("Posizione iniziale: " + posizione + " (stato " + stato + ")");

            // 4. Ciclo principale: i TARGET arrivano dal thread UDP
            //    (o dal canale TCP nelle versioni precedenti del protocollo)
            while (!udp.isDead()) {

                int[] target = attendiTarget(client, udp);
                if (target == null) {
                    break; // DIE o thread UDP fermo
                }

                String destinazione = NodeMap.buildId(target[1], target[0]);
                System.out.println();
                System.out.println("Nuovo obiettivo: " + destinazione);

                if (!mappa.containsNode(destinazione)) {
                    // un punto fuori dal dungeon bloccherebbe il personaggio
                    System.out.println("Obiettivo fuori dalla mappa, ignorato: " + destinazione);
                    continue;
                }

                int erroriConsecutivi = 0;

                // Il percorso viene ricalcolato a ogni passo, partendo dalla
                // posizione realmente comunicata dal server.
                // Se l'obiettivo coincide con la posizione corrente il
                // personaggio non si muove: il ciclo non parte nemmeno.
                while (!posizione.equals(destinazione)
                        && !udp.isDead()
                        && !udp.hasPendingTarget()
                        && !client.hasTcpTarget()
                        && !udp.isObiettivoRaggiunto()) {

                    List<String> percorso = mappa.shortestPath(posizione, destinazione);

                    if (percorso == null || percorso.size() < 2) {
                        System.out.println("Nessun percorso disponibile da "
                                + posizione + " a " + destinazione);
                        break;
                    }

                    NodeMap passo = new NodeMap(percorso.get(1));

                    // 5. MOVE,colonna,riga -> OK/ERROR,colonna,riga,stato
                    Client.Risposta r = client.sendMove(passo.getColonna(), passo.getRiga());
                    System.out.println("MOVE," + passo.getColonna() + "," + passo.getRiga()
                            + " -> " + r);

                    String nuovaPosizione = NodeMap.buildId(r.getRiga(), r.getColonna());
                    if (!mappa.containsNode(nuovaPosizione)) {
                        throw new IOException("Posizione fuori mappa dal server: " + r);
                    }
                    posizione = nuovaPosizione;
                    if (!r.getStato().isEmpty()) {
                        stato = r.getStato();
                    }

                    if (r.isSuccess()) {
                        System.out.println("Obiettivo raggiunto!");
                        break;
                    }
                    if (r.isFail()) {
                        System.out.println("Un altro personaggio ha raggiunto l'obiettivo.");
                        break;
                    }
                    if (r.isError()) {
                        erroriConsecutivi++;
                        System.out.println("Movimento non eseguito, posizione: " + posizione);
                        if (erroriConsecutivi >= MAX_ERRORI_CONSECUTIVI) {
                            System.out.println("Troppi errori consecutivi: attendo un nuovo obiettivo.");
                            break;
                        }
                    } else {
                        erroriConsecutivi = 0;
                    }

                    try {
                        Thread.sleep(PAUSA_MS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }

            System.out.println("Fine partita. Punti: " + udp.getPunti()
                    + ", stato: " + udp.getStato());

        } finally {
            udp.shutdown();
        }
    }

    /**
     * Attende il prossimo TARGET, da UDP (protocollo attuale) o da TCP
     * (versioni precedenti). Restituisce {colonna, riga}, oppure null se il
     * personaggio è morto.
     */
    private static int[] attendiTarget(Client client, UDPCharacter udp) throws IOException {
        try {
            while (!udp.isDead()) {
                int[] t = client.takeTcpTarget();
                if (t != null) {
                    return t;
                }
                if (udp.awaitTarget(200)) {
                    return udp.takeTarget();
                }
                String msg = client.pollMessage(200);
                if (msg != null && !client.hasTcpTarget()) {
                    System.out.println("Messaggio inatteso sul canale principale: " + msg);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return null;
    }
}
