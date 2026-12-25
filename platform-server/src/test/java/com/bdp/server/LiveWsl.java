package com.bdp.server;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class LiveWsl {
    private LiveWsl() {}

    static void require(int... ports) {
        for (int port : ports) {
            require("127.0.0.1", port);
        }
    }

    static void require(String host, int port) {
        assumeTrue(reachable(host, port), "Live service unavailable on " + host + ":" + port);
    }

    private static boolean reachable(String host, int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 600);
            return true;
        } catch (IOException unavailable) {
            return false;
        }
    }
}
