package id.nitipyuk.client.discovery;

import java.net.InetAddress;
import java.util.Objects;

/** An untrusted endpoint suggestion returned by UDP discovery; TCP authentication is still required. */
public record ServerCandidate(InetAddress address, int tcpPort) {
    public ServerCandidate {
        Objects.requireNonNull(address, "address");
        if (tcpPort < 1 || tcpPort > 65535) {
            throw new IllegalArgumentException("TCP port must be 1..65535");
        }
    }

    public String endpointLabel() {
        String host = address.getHostAddress();
        return address.getAddress().length == 16 ? "[" + host + "]:" + tcpPort : host + ":" + tcpPort;
    }
}
