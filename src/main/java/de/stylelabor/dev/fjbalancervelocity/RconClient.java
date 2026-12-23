package de.stylelabor.dev.fjbalancervelocity;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Minimal RCON client. The connection stays open between commands, because Minecraft writes every
 * new RCON connection to its log. Not thread-safe, except for {@link #close()}.
 */
class RconClient implements AutoCloseable {

    private static final int TIMEOUT_MILLIS = 3000;
    private static final int TYPE_LOGIN = 3;
    private static final int TYPE_COMMAND = 2;
    /** Minecraft splits longer answers into several packets. */
    private static final int MAX_BODY_LENGTH = 4096;
    private static final int MAX_PACKET_LENGTH = 1 << 16;

    private record Packet(int id, byte[] body) {
    }

    private final Socket socket = new Socket();
    private final DataInputStream in;
    private int lastId;

    RconClient(String host, int port, String password) throws IOException {
        try {
            socket.connect(new InetSocketAddress(host, port), TIMEOUT_MILLIS);
            socket.setSoTimeout(TIMEOUT_MILLIS);
            in = new DataInputStream(socket.getInputStream());
            send(TYPE_LOGIN, password);
            if (receive().id() != lastId) {
                throw new IOException("wrong RCON password");
            }
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    String command(String command) throws IOException {
        send(TYPE_COMMAND, command);
        StringBuilder answer = new StringBuilder();
        Packet packet;
        do {
            try {
                packet = receive();
            } catch (SocketTimeoutException e) {
                if (answer.isEmpty()) {
                    throw e;
                }
                break; // The answer was exactly as long as one packet
            }
            if (packet.id() != lastId) {
                throw new IOException("unexpected RCON answer");
            }
            answer.append(new String(packet.body(), StandardCharsets.UTF_8));
        } while (packet.body().length >= MAX_BODY_LENGTH);
        return answer.toString();
    }

    private void send(int type, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        lastId++;
        socket.getOutputStream().write(ByteBuffer.allocate(body.length + 14).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(body.length + 10).putInt(lastId).putInt(type).put(body).putShort((short) 0).array());
    }

    private Packet receive() throws IOException {
        int length = Integer.reverseBytes(in.readInt());
        if (length < 10 || length > MAX_PACKET_LENGTH) {
            throw new IOException("not an RCON server");
        }
        ByteBuffer data = ByteBuffer.wrap(in.readNBytes(length)).order(ByteOrder.LITTLE_ENDIAN);
        if (data.remaining() < length) {
            throw new IOException("RCON connection closed");
        }
        int id = data.getInt();
        data.getInt(); // Type, not needed
        byte[] body = new byte[length - 10];
        data.get(body);
        return new Packet(id, body);
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // Nothing left to clean up
        }
    }
}
