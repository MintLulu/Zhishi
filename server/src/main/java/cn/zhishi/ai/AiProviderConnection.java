package cn.zhishi.ai;

import java.net.URI;
import java.util.Locale;
import java.util.Map;
import static cn.zhishi.core.Api.*;

record AiProviderConnection(String protocol, URI endpoint, String model) {
    static AiProviderConnection read(Map<String,Object> input) {
        String protocol = choice(input, "protocol", ByokEndpoint.OPENAI_CHAT_COMPLETIONS, ByokEndpoint.ANTHROPIC_MESSAGES);
        try {
            URI endpoint = ByokEndpoint.parse(protocol, str(input, "endpoint", 2048, true));
            String model = ByokEndpoint.modelFor(endpoint, str(input, "model", 200, false));
            if (!model.matches("[A-Za-z0-9][A-Za-z0-9._:/+\\-]{0,199}")) throw bad("请输入有效模型名称");
            return new AiProviderConnection(protocol, endpoint, model);
        } catch (IllegalArgumentException invalid) {
            throw bad("AI 服务地址或模型无效");
        }
    }

    static String submittedKey(Map<String,Object> input) {
        String key = str(input, "apiKey", 2048, false);
        if (!key.isEmpty() && !key.matches("[!-~]+")) throw bad("API Key 格式无效");
        return key;
    }

    boolean canRetain(AiProviderConnection previous) {
        return ByokEndpoint.canReuseKey(previous.protocol, previous.endpoint, protocol, endpoint);
    }

    void requireSafeMetadata(String key) {
        if (endpoint.toString().contains(key) || endpoint.getHost().contains(key.toLowerCase(Locale.ROOT))
                || model.contains(key)) {
            throw bad("请只在密钥字段填写服务密钥");
        }
    }

    String officialProvider() {
        return ByokEndpoint.presets().stream()
            .filter(preset -> protocol.equals(preset.get("protocol")) && endpoint.toString().equals(preset.get("endpoint")))
            .map(preset -> ByokEndpoint.isDeepSeek(endpoint) ? "DEEPSEEK" : preset.get("id"))
            .findFirst().orElse("");
    }

    String binding(String scope) {
        return String.join("\n", scope, protocol, endpoint.toString(), model);
    }

    static boolean excludesKey(String key, String payload) {
        return !payload.contains(key) && !payload.contains(key.replace("\\","\\\\").replace("\"","\\\""));
    }
}
