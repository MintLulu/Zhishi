package cn.zhishi.account;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class CredentialsIssuer {
    private final PasswordEncoder passwords;

    public CredentialsIssuer(PasswordEncoder passwords) {
        this.passwords = passwords;
    }

    public Issued issue() {
        String setupToken = InitialCredentials.generate();
        return new Issued(setupToken, passwords.encode(Tokens.random()), Tokens.sha256(setupToken));
    }

    public record Issued(String setupToken, String passwordHash, String setupDigest) {
        public Map<String, Object> payload(String id) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("id", id);
            body.put("setupToken", setupToken);
            return body;
        }
    }
}
