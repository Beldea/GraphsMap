import javax.xml.crypto.Data;
import java.io.IOException;
import java.net.*;

public class UDPclient {
    // socket
    private DatagramSocket socket;
            //indirizzo destinatario;
    private Inet4Address address;
    //buffer per i dati
    private byte[] buf;

    public UDPclient() throws SocketException, UnknownHostException {
        socket = new DatagramSocket();
        address = (Inet4Address) Inet4Address.getByName("127.0.0.1");
    }

    public void sendData(String msg){
        buf = msg.getBytes();
        DatagramPacket packet = new DatagramPacket(buf ,buf.length ,address, 9000 );
        try {
            socket.send(packet);
        } catch (IOException e) {
            System.out.println("nulla è stato inviato");
        }
    }
    public void close(){
        socket.close();
    }
}
