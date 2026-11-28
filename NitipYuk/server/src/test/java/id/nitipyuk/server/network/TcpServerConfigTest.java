package id.nitipyuk.server.network;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

import java.net.InetAddress;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class TcpServerConfigTest {
    @Test
    void allowsIpv6UniqueLocalAddresses() throws Exception {
        for (byte prefix : new byte[] {(byte) 0xfc, (byte) 0xfd}) {
            byte[] bytes = new byte[16];
            bytes[0] = prefix;
            InetAddress uniqueLocal = InetAddress.getByAddress(bytes);

            assertDoesNotThrow(() -> new TcpServerConfig(uniqueLocal, 5050, 1,
                    Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1), 2, 4096));
        }
    }
}
