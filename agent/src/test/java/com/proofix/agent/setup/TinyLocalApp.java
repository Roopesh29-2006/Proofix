package com.proofix.agent.setup;

import com.sun.net.httpserver.HttpServer;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * A stand-in app for tests that start a real process: answers 200 on every path of
 * {@code localhost:<port>} (both 127.0.0.1 and ::1, when the machine has IPv6) until it is stopped.
 */
public final class TinyLocalApp {
    private TinyLocalApp() {}

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        serve(InetAddress.getByName("127.0.0.1"), port);
        try {
            serve(InetAddress.getByName("::1"), port);
        } catch (java.io.IOException noIpv6) {
            // IPv4 only is fine
        }
        System.out.println("tiny app ready on " + port);
        Thread.currentThread().join();
    }

    private static void serve(InetAddress address, int port) throws java.io.IOException {
        HttpServer s = HttpServer.create(new InetSocketAddress(address, port), 16);
        s.createContext("/", x -> {
            byte[] b = "{\"status\":\"UP\"}".getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(200, b.length);
            try (var o = x.getResponseBody()) {
                o.write(b);
            }
        });
        s.start();
    }
}
