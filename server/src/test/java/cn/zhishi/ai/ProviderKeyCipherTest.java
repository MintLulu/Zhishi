package cn.zhishi.ai;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class ProviderKeyCipherTest {
    @Test
    void ciphertextIsRandomAndCanOnlyBeReadWithItsBinding() {
        var cipher=new ProviderKeyCipher(Base64.getEncoder().encodeToString(new byte[32]));
        String synthetic="fixture-key-for-vault-check";
        byte[] first=cipher.encrypt(synthetic,"owner-a\nendpoint-a");
        byte[] second=cipher.encrypt(synthetic,"owner-a\nendpoint-a");
        assertFalse(Arrays.equals(first,second));
        assertFalse(new String(first,StandardCharsets.ISO_8859_1).contains(synthetic));
        assertEquals(synthetic,cipher.decrypt(first,"owner-a\nendpoint-a").orElseThrow());
        assertTrue(cipher.decrypt(first,"owner-b\nendpoint-a").isEmpty());
        assertTrue(cipher.decrypt(first,"owner-a\nendpoint-b").isEmpty());
        first[first.length-1]^=1;
        assertTrue(cipher.decrypt(first,"owner-a\nendpoint-a").isEmpty());
    }

    @Test
    void absentOrWrongMasterCannotReadOldRows() {
        byte[] master=new byte[32];
        var cipher=new ProviderKeyCipher(Base64.getEncoder().encodeToString(master));
        byte[] stored=cipher.encrypt("fixture","binding");
        master[1]=1;
        assertTrue(new ProviderKeyCipher(Base64.getEncoder().encodeToString(master))
            .decrypt(stored,"binding").isEmpty());
        var disabled=new ProviderKeyCipher("bad");
        assertFalse(disabled.ready());
        assertTrue(disabled.decrypt(stored,"binding").isEmpty());
    }
}
