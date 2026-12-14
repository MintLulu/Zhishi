package cn.zhishi.moderation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

/** Immutable after construction. Each match maps back to the original UTF-16 span. */
@Component
public final class SensitiveWords {
    private static final class Node {
        final Map<Integer,Node> edges=new HashMap<>();
        Node fail;
        int length;
    }
    private final Node root=new Node();

    @Autowired
    public SensitiveWords(@Value("${MODERATION_DICTIONARY:classpath:moderation.txt}") Resource dictionary) throws IOException {
        this(dictionary.getContentAsString(StandardCharsets.UTF_8).lines().toList());
    }

    public SensitiveWords(List<String> lines) {
        int budget=200_000;
        for(String line:lines) {
            if(line.isBlank() || line.stripLeading().startsWith("#")) continue;
            int[] key=normalize(line,null,null);
            if(key.length<3 || key.length>128 || (budget-=key.length)<0)
                throw new IllegalArgumentException("敏感词库条目长度或总量不符合限制");
            Node node=root;
            for(int c:key) node=node.edges.computeIfAbsent(c,k->new Node());
            node.length=key.length;
        }
        if(root.edges.isEmpty()) throw new IllegalArgumentException("敏感词库为空");
        root.fail=root;
        var queue=new ArrayDeque<Node>();
        for(Node child:root.edges.values()) {
            child.fail=root;
            queue.add(child);
        }
        while(!queue.isEmpty()) {
            Node parent=queue.remove();
            parent.edges.forEach((c,child)->{
                child.fail=advance(parent.fail,c);
                child.length=Math.max(child.length,child.fail.length);
                queue.add(child);
            });
        }
    }

    private Node advance(Node node,int c) {
        while(node!=root && !node.edges.containsKey(c)) node=node.fail;
        return node.edges.getOrDefault(c,root);
    }

    private static int[] normalize(String raw,List<Integer> starts,List<Integer> ends) {
        var out=new StringBuilder();
        for(int i=0;i<raw.length();) {
            int start=i;
            int point=raw.codePointAt(i);
            i+=Character.charCount(point);
            // Avoid allocating a substring and a Normalizer buffer per common OCR character.
            if(point<128 || (point>=0x4e00 && point<=0x9fff)) {
                if(Character.isLetterOrDigit(point)) {
                    out.appendCodePoint(Character.toLowerCase(point));
                    if(starts!=null) { starts.add(start); ends.add(i); }
                }
                continue;
            }
            String part=Normalizer.normalize(raw.substring(start,i),Normalizer.Form.NFKC);
            // Match toned pinyin against explicitly configured phrases, not phonetic initials.
            if(Character.UnicodeScript.of(part.codePointAt(0))==Character.UnicodeScript.LATIN)
                part=Normalizer.normalize(part,Normalizer.Form.NFD);
            for(int j=0;j<part.length();) {
                int c=part.codePointAt(j);
                j+=Character.charCount(c);
                if(!Character.isLetterOrDigit(c)) continue;
                out.appendCodePoint(Character.toLowerCase(c));
                if(starts!=null) { starts.add(start); ends.add(i); }
            }
        }
        return out.codePoints().toArray();
    }

    public String mask(String raw) {
        var starts=new ArrayList<Integer>();
        var ends=new ArrayList<Integer>();
        int[] key=normalize(raw,starts,ends);
        int[] delta=new int[raw.length()+1];
        Node node=root;
        for(int i=0;i<key.length;i++) {
            node=advance(node,key[i]);
            if(node.length==0) continue;
            delta[starts.get(i+1-node.length)]++;
            delta[ends.get(i)]--;
        }
        var result=new StringBuilder();
        int depth=0;
        for(int i=0;i<raw.length();i++) {
            if(depth==0 && delta[i]>0) result.append("***");
            depth+=delta[i];
            if(depth==0) result.append(raw.charAt(i));
        }
        return result.toString();
    }

    /** One batch per write. Never put the original content in a response or a log. */
    public final class Batch {
        private boolean changed;
        public String apply(String raw) {
            String safe=mask(raw);
            changed|=!raw.equals(safe);
            return safe;
        }
        public Map<String,Object> result(Map<String,Object> response) {
            if(!changed) return response;
            var copy=new LinkedHashMap<>(response);
            copy.put("filtered",true);
            return copy;
        }
    }
}
