package id.nitipyuk.client.auth;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;

/** An explicitly entered loopback or private LAN address. Hostnames are not resolved. */
public record ServerEndpoint(InetAddress address, int port) {
    public ServerEndpoint {
        if (address == null || !isPrivate(address) || port < 1 || port > 65_535) {
            throw new IllegalArgumentException("Gunakan alamat IP lokal atau jaringan privat dan port 1–65535.");
        }
    }

    public static ServerEndpoint parse(String addressText, String portText) {
        if (portText == null || !portText.strip().matches("[0-9]{1,5}")) {
            throw new IllegalArgumentException("Masukkan port antara 1 dan 65535.");
        }
        int port = Integer.parseInt(portText.strip());
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("Masukkan port antara 1 dan 65535.");
        }
        String literal = addressText == null ? "" : addressText.strip();
        try {
            if (literal.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) {
                String[] parts = literal.split("\\.");
                byte[] bytes = new byte[4];
                for (int index = 0; index < bytes.length; index++) {
                    int octet = Integer.parseInt(parts[index]);
                    if (octet > 255) {
                        throw new UnknownHostException();
                    }
                    bytes[index] = (byte) octet;
                }
                return new ServerEndpoint(InetAddress.getByAddress(bytes), port);
            }
            if (literal.indexOf(':') >= 0 && literal.matches("[a-fA-F0-9:]{2,39}")) {
                InetAddress address = InetAddress.getByName(literal);
                if (address instanceof Inet6Address) {
                    return new ServerEndpoint(address, port);
                }
            }
        } catch (UnknownHostException ignored) {
            // Only numeric literals are parsed, so no DNS lookup is needed.
        }
        throw new IllegalArgumentException("Masukkan alamat IP lokal atau jaringan privat yang valid.");
    }

    private static boolean isPrivate(InetAddress address) {
        byte[] bytes = address.getAddress();
        return address.isLoopbackAddress() || address.isSiteLocalAddress()
                || (address instanceof Inet6Address && (bytes[0] & 0xff & 0xfe) == 0xfc);
    }
}
