package cn.zhishi.ai;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.hc.client5.http.DnsResolver;

final class ByokEndpoint {
    static final String OPENAI_CHAT_COMPLETIONS = "OPENAI_CHAT_COMPLETIONS";
    static final String ANTHROPIC_MESSAGES = "ANTHROPIC_MESSAGES";
    static final URI OPENAI = URI.create("https://api.openai.com/v1/chat/completions");
    private static final URI ANTHROPIC = URI.create("https://api.anthropic.com/v1/messages");
    private static final URI DEEPSEEK_OPENAI = URI.create("https://api.deepseek.com/chat/completions");
    private static final URI DEEPSEEK_ANTHROPIC = URI.create("https://api.deepseek.com/anthropic/v1/messages");
    private static final String DEEPSEEK_MODEL = "deepseek-flash";
    private static final Pattern DNS_HOST = Pattern.compile(
        "(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?");
    private static final Pattern PATH = Pattern.compile("(?:/[A-Za-z0-9._~-]+)+");
    private static final Set<String> INTERNAL_SUFFIXES = Set.of(
        "alt", "arpa", "corp", "example", "home", "internal", "intranet", "invalid", "lan", "local",
        "localdomain", "localhost", "onion", "private", "test");
    private static final List<Map<String, String>> PRESETS = List.of(
        Map.of("id", "OPENAI", "label", "OpenAI", "protocol", OPENAI_CHAT_COMPLETIONS, "endpoint", OPENAI.toString()),
        Map.of("id", "ANTHROPIC", "label", "Anthropic", "protocol", ANTHROPIC_MESSAGES, "endpoint", ANTHROPIC.toString()),
        Map.of("id", "DEEPSEEK_OPENAI", "label", "DeepSeek（Chat Completions）", "protocol", OPENAI_CHAT_COMPLETIONS,
            "endpoint", DEEPSEEK_OPENAI.toString(), "model", DEEPSEEK_MODEL),
        Map.of("id", "DEEPSEEK_ANTHROPIC", "label", "DeepSeek（Messages）", "protocol", ANTHROPIC_MESSAGES,
            "endpoint", DEEPSEEK_ANTHROPIC.toString(), "model", DEEPSEEK_MODEL));

    static URI parse(String protocol, String endpoint) {
        String suffix = switch (protocol) {
            case OPENAI_CHAT_COMPLETIONS -> "/chat/completions";
            case ANTHROPIC_MESSAGES -> "/messages";
            case null, default -> throw invalidEndpoint();
        };
        if (endpoint == null || endpoint.length() > 2048) throw invalidEndpoint();
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException invalid) {
            throw invalidEndpoint();
        }
        String host = uri.getHost();
        String path = uri.getRawPath();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || path == null
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || !validHost(host) || !validAuthority(uri, host) || !PATH.matcher(path).matches()
                || !path.endsWith(suffix) || !uri.normalize().getRawPath().equals(path)) {
            throw invalidEndpoint();
        }
        return URI.create("https://" + host.toLowerCase(Locale.ROOT) + path);
    }

    static List<Map<String, String>> presets() {
        return PRESETS;
    }

    static String modelFor(URI endpoint, String requested) {
        if (requested != null && !requested.isBlank()) return requested;
        if (isDeepSeek(endpoint)) return DEEPSEEK_MODEL;
        throw new IllegalArgumentException("请输入模型名称");
    }

    static boolean canReuseKey(String oldProtocol, URI oldEndpoint, String newProtocol, URI newEndpoint) {
        return oldProtocol.equals(newProtocol) && oldEndpoint.equals(newEndpoint)
            || deepSeekPair(oldProtocol, oldEndpoint) && deepSeekPair(newProtocol, newEndpoint);
    }

    static boolean isDeepSeek(URI endpoint) {
        return DEEPSEEK_OPENAI.equals(endpoint) || DEEPSEEK_ANTHROPIC.equals(endpoint);
    }

    private static boolean deepSeekPair(String protocol, URI endpoint) {
        return OPENAI_CHAT_COMPLETIONS.equals(protocol) && DEEPSEEK_OPENAI.equals(endpoint)
            || ANTHROPIC_MESSAGES.equals(protocol) && DEEPSEEK_ANTHROPIC.equals(endpoint);
    }

    private static IllegalArgumentException invalidEndpoint() {
        return new IllegalArgumentException("请输入匹配协议的公网 HTTPS 接口地址");
    }

    private static boolean validAuthority(URI uri, String host) {
        int port = uri.getPort();
        return (port == -1 && host.equals(uri.getRawAuthority()))
            || (port == 443 && (host + ":443").equals(uri.getRawAuthority()));
    }

    private static boolean validHost(String host) {
        String lower = host.toLowerCase(Locale.ROOT);
        return lower.length() <= 253 && DNS_HOST.matcher(lower).matches()
            && !INTERNAL_SUFFIXES.contains(lower.substring(lower.lastIndexOf('.') + 1));
    }

    @FunctionalInterface
    interface AddressLookup {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    static final class PublicDnsResolver implements DnsResolver {
        private final AddressLookup lookup;

        PublicDnsResolver(AddressLookup lookup) {
            this.lookup = lookup;
        }

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            if (!validHost(host)) throw invalidAddress();
            InetAddress[] addresses = lookup.resolve(host + ".");
            if (addresses.length == 0) throw invalidAddress();
            for (InetAddress address : addresses) {
                if (!publicAddress(address) || address.isLoopbackAddress()) throw invalidAddress();
            }
            return addresses;
        }

        @Override
        public String resolveCanonicalHostname(String host) {
            return host;
        }

        private static UnknownHostException invalidAddress() {
            return new UnknownHostException("Provider DNS address is not eligible");
        }

        private static boolean publicAddress(InetAddress address) {
            byte[] ip = address.getAddress();
            int first = Byte.toUnsignedInt(ip[0]);
            int second = Byte.toUnsignedInt(ip[1]);
            int third = Byte.toUnsignedInt(ip[2]);
            if (ip.length == 16) {
                // Global unicast only, excluding special-purpose, documentation and transition ranges.
                return (first & 0xe0) == 0x20
                    && !(first == 0x20 && second == 0x01 && (third < 0x02 || third == 0x0d && ip[3] == (byte) 0xb8))
                    && !(first == 0x20 && second == 0x02)
                    && !(first == 0x3f && second == 0xfe)
                    && !(first == 0x3f && second == 0xff && third < 0x10);
            }
            // IANA special-use ranges and non-unicast IPv4 are ineligible.
            return first != 0 && first != 10 && first != 127 && first < 224
                && !(first == 100 && second >= 64 && second <= 127)
                // Azure exposes host infrastructure through this virtual address.
                && !(first == 168 && second == 63 && third == 129 && ip[3] == 16)
                && !(first == 169 && second == 254)
                && !(first == 172 && second >= 16 && second <= 31)
                && !(first == 192 && (second == 168 || second == 0 && (third == 0 || third == 2)
                    || second == 88 && third == 99))
                && !(first == 198 && (second == 18 || second == 19 || second == 51 && third == 100))
                && !(first == 203 && second == 0 && third == 113);
        }
    }

    private ByokEndpoint() {}
}
