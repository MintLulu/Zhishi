package cn.zhishi.ai;

import static cn.zhishi.core.Api.bad;
import static cn.zhishi.core.Api.choice;
import static cn.zhishi.core.Api.str;
import cn.zhishi.common.ApiSupport.ApiProblem;
import cn.zhishi.common.Store;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AiProviderService {
    private static final Set<String> SAVE_FIELDS=Set.of("protocol","endpoint","model","apiKey");
    private final Store db;
    private final ProviderKeyCipher cipher;
    private final ByokTransport transport;

    AiProviderService(Store db,ProviderKeyCipher cipher,ByokTransport transport) {
        this.db=db;
        this.cipher=cipher;
        this.transport=transport;
    }

    public Map<String,Object> settings(String owner) {
        var stored=find(owner);
        var result=new LinkedHashMap<String,Object>();
        result.put("storageReady",cipher.ready());
        result.put("configured",stored.flatMap(this::key).isPresent());
        stored.ifPresent(item->{
            result.put("protocol",item.protocol());
            result.put("endpoint",item.endpoint().toString());
            result.put("model",item.model());
        });
        result.put("presets",ByokEndpoint.presets());
        return result;
    }

    @Transactional
    public Map<String,Object> save(String owner,Map<String,Object> input) {
        if (!cipher.ready()) throw new ApiProblem(503,"AI_KEY_STORAGE_UNAVAILABLE","暂时无法保存 AI 配置");
        if (!SAVE_FIELDS.containsAll(input.keySet())) throw bad("AI 配置包含不支持的字段");
        String protocol=choice(input,"protocol","OPENAI_CHAT_COMPLETIONS","ANTHROPIC_MESSAGES");
        URI endpoint;
        String model;
        try {
            endpoint=ByokEndpoint.parse(protocol,str(input,"endpoint",2048,true));
            model=ByokEndpoint.modelFor(endpoint,str(input,"model",200,false));
        } catch (IllegalArgumentException ignored) {
            throw bad("AI 服务地址或模型无效");
        }
        if (model==null || !model.matches("[A-Za-z0-9][A-Za-z0-9._:/+\\-]{0,199}")) throw bad("请输入有效模型名称");
        String submitted=str(input,"apiKey",2048,false);
        if (!submitted.isEmpty() && !submitted.matches("[!-~]+")) throw bad("API Key 格式无效");
        lockOwner(owner);
        String key=submitted;
        if (key.isEmpty()) {
            key=find(owner)
                .filter(old->ByokEndpoint.canReuseKey(old.protocol(),old.endpoint(),protocol,endpoint))
                .flatMap(this::key).orElseThrow(()->bad("请为当前服务填写 API Key"));
        }
        if (endpoint.toString().contains(key) || endpoint.getHost().contains(key.toLowerCase(Locale.ROOT))
                || model.contains(key)) {
            throw bad("请只在密钥字段填写服务密钥");
        }
        var binding=new Stored(owner,protocol,endpoint,model,new byte[0]);
        db.run("""
            INSERT INTO student_ai_settings(user_id,protocol,endpoint,model,key_ciphertext)
            VALUES(?,?,?,?,?) AS incoming
            ON DUPLICATE KEY UPDATE protocol=incoming.protocol,endpoint=incoming.endpoint,
                model=incoming.model,key_ciphertext=incoming.key_ciphertext
            """,owner,protocol,endpoint.toString(),model,cipher.encrypt(key,binding.aad()));
        return settings(owner);
    }

    @Transactional
    public Map<String,Object> delete(String owner) {
        lockOwner(owner);
        db.run("DELETE FROM student_ai_settings WHERE user_id=?",owner);
        return settings(owner);
    }

    public boolean configured(String owner) {
        return cipher.ready() && find(owner).flatMap(this::key).isPresent();
    }

    public Optional<String> complete(String owner,String system,String user,int maxTokens) {
        if (!cipher.ready()) return Optional.empty();
        return find(owner).flatMap(item->key(item).flatMap(secret->
            transport.complete(item.protocol(),item.endpoint(),item.model(),secret,system,user,maxTokens)));
    }

    public Optional<String> generation(String owner) {
        if (!cipher.ready()) return Optional.empty();
        return find(owner).filter(row->key(row).isPresent()).map(Stored::generation);
    }

    public boolean allows(String owner,String generation,String payload) {
        return find(owner).filter(row->row.generation().equals(generation))
            .flatMap(this::key)
            .map(secret->!payload.contains(secret) &&
                !payload.contains(secret.replace("\\","\\\\").replace("\"","\\\"")))
            .orElse(false);
    }

    public Optional<String> complete(String owner,String generation,String system,String user,int maxTokens) {
        return find(owner).filter(row->row.generation().equals(generation))
            .flatMap(item->key(item).flatMap(secret->
                transport.complete(item.protocol(),item.endpoint(),item.model(),secret,system,user,maxTokens)));
    }

    private Optional<Stored> find(String owner) {
        return db.find("""
            SELECT protocol,endpoint,model,key_ciphertext FROM student_ai_settings WHERE user_id=?
            """,owner).map(row->new Stored(owner,(String)row.get("protocol"),URI.create((String)row.get("endpoint")),
                (String)row.get("model"),(byte[])row.get("key_ciphertext")));
    }

    private Optional<String> key(Stored row) {
        return cipher.decrypt(row.ciphertext(),row.aad());
    }

    private void lockOwner(String owner) {
        db.row("SELECT id FROM app_user WHERE id=? FOR UPDATE",owner);
    }

    private record Stored(String owner,String protocol,URI endpoint,String model,byte[] ciphertext) {
        String aad() {
            return String.join("\n",owner,protocol,endpoint.toString(),model);
        }

        String generation() {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(ciphertext));
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException("SHA-256 unavailable");
            }
        }

    }
}
