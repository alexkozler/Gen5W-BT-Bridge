import com.gen5w.bridge.core.ClientSession;
import com.gen5w.bridge.core.Clock;
import com.gen5w.bridge.core.Closing;
import com.gen5w.bridge.core.EchoHandler;
import com.gen5w.bridge.core.Json;
import com.gen5w.bridge.core.PingStats;
import com.gen5w.bridge.core.Pinger;
import com.gen5w.bridge.core.Protocol;
import com.gen5w.bridge.core.ServerSession;
import com.gen5w.bridge.core.StreamConnection;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * The bridge's protocol over TCP on a PC, for developing without the car. No vehicle data: the
 * same EchoHandler the head unit serves.
 *
 *   serve [--bind ADDRESS] [--port N] [--close-after S]
 *                                      answer hello/ping; binds 127.0.0.1 unless told otherwise
 *                                      (use your PC's LAN address to reach it from the phone app's
 *                                      "TCP test"; nothing here is authenticated, so only on a
 *                                      network you trust). --close-after: S seconds into each
 *                                      connection, end it as the head unit does when the car turns
 *                                      off (bridge.closing "shutdown", then close)
 *   client HOST PORT [COUNT]           hello plus COUNT pings (default 20)
 */
public final class MockServer {
    public static void main(String[] a) throws Exception {
        if (a.length >= 1 && a[0].equals("serve")) {
            String bind = "127.0.0.1";
            int port = 47123;
            int closeAfter = -1;
            for (int i = 1; i + 1 < a.length; i += 2) {
                if (a[i].equals("--bind")) bind = a[i + 1];
                else if (a[i].equals("--port")) port = Integer.parseInt(a[i + 1]);
                else if (a[i].equals("--close-after")) closeAfter = Integer.parseInt(a[i + 1]);
            }
            serve(bind, port, closeAfter);
        } else if (a.length >= 3 && a[0].equals("client")) {
            client(a[1], Integer.parseInt(a[2]), a.length > 3 ? Integer.parseInt(a[3]) : 20);
        } else {
            System.err.println("usage: serve [--bind ADDRESS] [--port N] [--close-after S] | client HOST PORT [COUNT]");
            System.exit(2);
        }
    }

    static void serve(String bind, int port, final int closeAfter) throws IOException {
        final String instance = EchoHandler.randomId();
        final EchoHandler.ServerInfo info = new EchoHandler.ServerInfo("Gen5W Bridge mock server", "0.3.0", "pc", "tcp");
        ServerSocket ss = new ServerSocket(port, 4, InetAddress.getByName(bind));
        System.out.println("mock server: protocol " + Protocol.VERSION + " on " + bind + ":" + ss.getLocalPort() + ", instance " + instance);
        while (true) {
            final Socket s = ss.accept();
            new Thread("session") {
                public void run() {
                    try {
                        StreamConnection c = StreamConnection.tcp(s);
                        final String id = EchoHandler.randomId();
                        System.out.println("connection " + id + " from " + c.describe());
                        final ServerSession session = new ServerSession(c, new EchoHandler(info, Clock.MONOTONIC, instance, id),
                                Clock.MONOTONIC, Protocol.MAX_FRAME_BYTES, new ServerSession.Listener() {
                                    public void onEvent(String e) {
                                        System.out.println("  " + id + ": " + e);
                                    }
                                });
                        if (closeAfter >= 0) {
                            Thread t = new Thread("close-after") {
                                public void run() {
                                    try {
                                        if (session.awaitEnd(closeAfter * 1000L)) return;
                                        boolean hungUp = session.closeGracefully(Closing.SHUTDOWN, Closing.GRACE_MS);
                                        System.out.println("  " + id + ": closing sent; the client "
                                                + (hungUp ? "hung up as asked" : "did not hang up in time"));
                                    } catch (InterruptedException ignored) {
                                    }
                                }
                            };
                            t.setDaemon(true);
                            t.start();
                        }
                        session.run();
                        System.out.println("connection " + id + ": " + session.requests() + " requests");
                    } catch (IOException e) {
                        System.out.println("connection failed: " + e);
                    }
                }
            }.start();
        }
    }

    static void client(String host, int port, int count) throws Exception {
        ClientSession s = new ClientSession(StreamConnection.tcpConnect(host, port, 5000), Protocol.MAX_FRAME_BYTES, null);
        s.start();
        System.out.println("hello: " + Json.write(s.call("bridge.hello", Json.obj("protocol", Protocol.VERSION), 5000)));
        PingStats st = Pinger.run(s, count, 64, 5000, 0, null);
        System.out.println("ping: " + st.summary());
        s.close();
    }
}
