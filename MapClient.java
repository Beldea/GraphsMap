import java.io.IOException;
import java.util.List;
import java.util.Random;

public class MapClient {

    private static final String HOST = "192.168.4.44";
    private static final int PORTA = 9000;

    public static void main(String[] args) throws IOException {

        Random random = new Random();
        int personaggio = random.nextInt(3);

        if (personaggio < 0 || personaggio > 5) {
            throw new IllegalArgumentException(
                    "Il personaggio deve essere 0, 1 o 2");
        }

        try (Client client = new Client()) {

            // Connessione e login
            client.start(HOST, PORTA);

            DungeonMap mappa = client.login(personaggio);

            System.out.println(
                    "Personaggio " + personaggio + " collegato.");

            System.out.println("Mappa ricevuta:");
            System.out.println(mappa);

            if (mappa.getNodes().isEmpty()) {
                throw new IllegalStateException(
                        "La mappa non contiene nodi");
            }

            // Ricezione START,c,r
            String messaggio = client.readMessage();

            if (messaggio == null || !messaggio.startsWith("START,")) {
                throw new IOException(
                        "Atteso START,c,r, ricevuto: " + messaggio);
            }

            String[] startParti = messaggio.split(",");

            if (startParti.length != 3) {
                throw new IOException(
                        "Messaggio START non valido: " + messaggio);
            }

            int colonna = Integer.parseInt(startParti[1]);
            int riga = Integer.parseInt(startParti[2]);

            String posizione = NodeMap.buildId(riga, colonna);

            if (!mappa.containsNode(posizione)) {
                throw new IOException(
                        "Posizione iniziale non presente nella mappa: "
                                + posizione);
            }

            System.out.println(
                    "Posizione iniziale: " + posizione);

            // Ciclo principale: ricezione degli obiettivi
            while (true) {

                String target = client.readMessage();

                if (target == null) {
                    throw new IOException(
                            "Connessione chiusa dal server");
                }

                String[] targetParti = target.split(",");

                if (targetParti.length != 3
                        || !targetParti[0].equals("TARGET")) {
                    throw new IOException(
                            "Messaggio TARGET non valido: " + target);
                }

                colonna = Integer.parseInt(targetParti[1]);
                riga = Integer.parseInt(targetParti[2]);

                String destinazione =
                        NodeMap.buildId(riga, colonna);

                System.out.println();
                System.out.println(
                        "Nuovo obiettivo: " + destinazione);

                // Controllo dell'obiettivo
                if (!mappa.containsNode(destinazione)) {
                    System.out.println(
                            "Obiettivo fuori dalla mappa: "
                                    + destinazione);
                    break;
                }

                // Obiettivo già raggiunto
                if (posizione.equals(destinazione)) {
                    System.out.println(
                            "L'obiettivo coincide con la posizione corrente.");
                    continue;
                }

                // Calcolo del percorso più breve
                List<String> percorso =
                        mappa.shortestPath(posizione, destinazione);

                if (percorso == null || percorso.size() < 2) {
                    System.out.println(
                            "Nessun percorso disponibile da "
                                    + posizione + " a " + destinazione);
                    break;
                }

                System.out.println("Percorso: " + percorso);

                boolean nuovoTarget = false;

                // Esecuzione del percorso
                for (int i = 1; i < percorso.size(); i++) {

                    String prossimoNodo = percorso.get(i);

                    NodeMap passo = new NodeMap(prossimoNodo);

                    String comando = "move,"
                            + passo.getColonna() + ","
                            + passo.getRiga();

                    String risposta =
                            client.sendCommand(comando);

                    System.out.println(
                            comando + " -> " + risposta);

                    if (risposta == null) {
                        throw new IOException(
                                "Connessione chiusa dal server");
                    }

                    String[] rispostaParti =
                            risposta.split(",");

                    if (rispostaParti.length != 3) {
                        throw new IOException(
                                "Risposta non valida: " + risposta);
                    }

                    String stato = rispostaParti[0];

                    // Coordinate restituite dal server
                    int nuovaColonna =
                            Integer.parseInt(rispostaParti[1]);

                    int nuovaRiga =
                            Integer.parseInt(rispostaParti[2]);

                    String nuovaPosizione =
                            NodeMap.buildId(nuovaRiga, nuovaColonna);

                    switch (stato) {

                        case "OK":

                            posizione = nuovaPosizione;

                            System.out.println(
                                    "Posizione aggiornata: " + posizione);

                            break;

                        case "SUCCESS":

                            posizione = nuovaPosizione;

                            System.out.println(
                                    "Obiettivo raggiunto!");

                            System.out.println(
                                    "Nuova posizione: " + posizione);

                            // Il server invierà un nuovo TARGET
                            nuovoTarget = true;

                            break;

                        case "FAIL":

                            posizione = nuovaPosizione;

                            System.out.println(
                                    "Un altro personaggio ha raggiunto "
                                            + "l'obiettivo.");

                            System.out.println(
                                    "Posizione aggiornata: " + posizione);

                            // Il server invierà un nuovo TARGET
                            nuovoTarget = true;

                            break;

                        case "ERROR":

                            System.out.println(
                                    "Movimento non valido: " + risposta);

                            // La posizione non viene aggiornata:
                            // il movimento non è stato eseguito.

                            nuovoTarget = true;

                            break;

                        default:

                            throw new IOException(
                                    "Risposta sconosciuta dal server: "
                                            + risposta);
                    }

                    if (nuovoTarget) {
                        break;
                    }

                    try {
                        Thread.sleep(500);

                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }

        } catch (NumberFormatException e) {

            throw new IOException(
                    "Coordinate ricevute dal server non valide", e);
        }
    }
}