package dev.codereview.web;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Finds the address at which other people reach this app, because {@code localhost} means their own computer to them. */
@Component
class ShareAddress {

    private final String configured;
    private final String listensOn;

    ShareAddress(@Value("${app.address:}") String configured, @Value("${server.address:}") String listensOn) {
        this.configured = configured.strip().replaceAll("/+$", "");
        this.listensOn = listensOn;
    }

    /** Returns an empty text when the address in the user's browser is the right one, or no better one is known. */
    String of(HttpServletRequest request) {
        if (configured.matches("(?i)https?://.+")) {
            return configured;
        }
        if (!isThisComputer(request.getServerName()) || isThisComputer(listensOn)) {
            return "";
        }
        String own = networkAddress();
        return own == null ? "" : request.getScheme() + "://" + own + ":" + request.getServerPort()
                + request.getContextPath();
    }

    private static boolean isThisComputer(String name) {
        return name.equalsIgnoreCase("localhost") || name.startsWith("127.") || name.equals("::1") || name.equals("[::1]");
    }

    private static String networkAddress() {
        // Connecting a datagram socket sends nothing. It only picks the network that leads outside.
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(new InetSocketAddress("192.0.2.1", 9));
            InetAddress own = socket.getLocalAddress();
            return own instanceof Inet4Address && !own.isAnyLocalAddress() && !own.isLoopbackAddress()
                    ? own.getHostAddress() : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
