package cn.zhishi.ai;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ByokEndpointTest {
    @Test
    void canonicalizesTheEndpointUsedForBothRequestsAndKeyReuse() {
        var exact = ByokEndpoint.parse("OPENAI_CHAT_COMPLETIONS", "HTTPS://API.OPENAI.COM:443/v1/chat/completions");
        assertEquals("https://api.openai.com/v1/chat/completions", exact.toString());
        assertTrue(ByokEndpoint.canReuseKey("OPENAI_CHAT_COMPLETIONS", exact, "OPENAI_CHAT_COMPLETIONS",
            ByokEndpoint.parse("OPENAI_CHAT_COMPLETIONS", "https://api.openai.com/v1/chat/completions")));
        assertFalse(ByokEndpoint.canReuseKey("OPENAI_CHAT_COMPLETIONS", exact, "OPENAI_CHAT_COMPLETIONS",
            ByokEndpoint.parse("OPENAI_CHAT_COMPLETIONS", "https://gateway.example.com/v1/chat/completions")));
        assertEquals(4, ByokEndpoint.presets().size());
        assertEquals(4, Set.copyOf(ByokEndpoint.presets().stream().map(preset -> preset.get("id")).toList()).size());
    }

    @Test
    void onlyTheExactDeepSeekEndpointsShareDefaultsAndKeyReuse() {
        var openAi = URI.create("https://api.deepseek.com/chat/completions");
        var anthropic = URI.create("https://api.deepseek.com/anthropic/v1/messages");
        var custom = URI.create("https://api.deepseek.com/other/v1/messages");
        assertEquals("deepseek-flash", ByokEndpoint.modelFor(openAi, ""));
        assertEquals("deepseek-flash", ByokEndpoint.modelFor(anthropic, ""));
        assertEquals("custom-model", ByokEndpoint.modelFor(openAi, "custom-model"));
        assertThrows(IllegalArgumentException.class, () -> ByokEndpoint.modelFor(custom, ""));
        assertTrue(ByokEndpoint.canReuseKey("OPENAI_CHAT_COMPLETIONS", openAi, "ANTHROPIC_MESSAGES", anthropic));
        assertTrue(ByokEndpoint.canReuseKey("ANTHROPIC_MESSAGES", anthropic, "OPENAI_CHAT_COMPLETIONS", openAi));
        assertFalse(ByokEndpoint.canReuseKey("OPENAI_CHAT_COMPLETIONS", openAi, "ANTHROPIC_MESSAGES", custom));
    }

    @Test
    void rejectsNonPublicAndAmbiguousEndpointAddressesBeforeDialing() {
        for (String invalid : new String[] {
            "http://api.example.com/v1/chat/completions",
            "https://api.example.com:444/v1/chat/completions",
            "https://name:pass@api.example.com/v1/chat/completions",
            "https://api.example.com/v1/chat/completions?query=1",
            "https://api.example.com/v1/chat/completions#fragment",
            "https://127.0.0.1/v1/chat/completions",
            "https://[::1]/v1/chat/completions",
            "https://gateway.local/v1/chat/completions",
            "https://gateway.internal/v1/chat/completions",
            "https://api.example.com/v1/../chat/completions",
            "https://api.example.com/v1/%2F/chat/completions",
            "https://api.example.com//v1/chat/completions",
            "https://api.example.com/v1/messages"
        }) {
            assertThrows(IllegalArgumentException.class,
                () -> ByokEndpoint.parse("OPENAI_CHAT_COMPLETIONS", invalid), invalid);
        }
    }

    @Test
    void resolverFailsClosedOnAnyNonPublicAnswer() throws Exception {
        InetAddress publicAddress = InetAddress.getByName("1.1.1.1");
        InetAddress publicIpv6 = InetAddress.getByName("2606:4700:4700::1111");
        for (String rejected : new String[] {
            "0.0.0.0", "10.0.0.1", "100.64.0.1", "127.0.0.1", "168.63.129.16", "169.254.169.254",
            "172.16.0.1", "192.168.0.1", "198.19.0.1", "239.0.0.1", "::1", "fc00::1",
            "fe80::1", "2001:db8::1", "2002::1", "::ffff:127.0.0.1"
        }) {
            InetAddress prohibited = InetAddress.getByName(rejected);
            var resolver = new ByokEndpoint.PublicDnsResolver(host -> new InetAddress[] {publicAddress, prohibited});
            assertThrows(UnknownHostException.class, () -> resolver.resolve("gateway.example.com"), rejected);
        }
        var lookups = new AtomicInteger();
        var resolver = new ByokEndpoint.PublicDnsResolver(host -> {
            assertEquals("gateway.example.com.", host);
            lookups.incrementAndGet();
            return new InetAddress[] {publicAddress, publicIpv6};
        });
        var addresses = resolver.resolve("gateway.example.com", 443);
        assertEquals(1, lookups.get());
        assertEquals(publicAddress, addresses.get(0).getAddress());
        assertEquals(publicIpv6, addresses.get(1).getAddress());
        assertTrue(addresses.stream().noneMatch(java.net.InetSocketAddress::isUnresolved));
    }
}
