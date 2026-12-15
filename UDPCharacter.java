import java.io.IOException;
import java.net.*;
import java.sql.SQLOutput;

public class UDPCharacter  extends Thread{
    private DatagramSocket socket;
    private boolean running;
    private byte[] buf =  new byte[256];

    /**
     * Crea il socket udp in ascolto
     * @throws SocketException
     */
    public UDPCharacter() throws SocketException {
        socket = new DatagramSocket(9000);
    }
    public void run(){
    running = true;

    while(running){

        try {
            // Ricevo un datagramma
            DatagramPacket packet = new DatagramPacket(buf, buf.length);
            socket.receive(packet);

            InetAddress address = packet.getAddress();
            int port = packet.getPort();

            String received = new String(buf, 0, buf.length);

            System.out.println(received.trim());

        } catch (IOException ioe) {
            running = false;
        }
    }
    }
}
