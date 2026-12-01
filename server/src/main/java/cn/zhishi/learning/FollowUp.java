package cn.zhishi.learning;

import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.core.Api.*;
import cn.zhishi.common.Store;
import java.util.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/recitations/{id}/follow-up")
public class FollowUp {
    public record Prompt(String key,String question,String answer) {}
    private final Store db;
    public FollowUp(Store db) { this.db=db; }

    @GetMapping
    @Transactional(readOnly=true)
    public List<Prompt> questions(@PathVariable String id) { return prompts(id,false); }

    @PutMapping("/{key}")
    @Transactional
    public Prompt save(@PathVariable String id,@PathVariable String key,@RequestBody Map<String,Object> input) {
        var prompt=prompts(id,true).stream().filter(item->item.key().equals(key)).findFirst().orElseThrow(
            ()->bad("未找到这条追问")
        );
        if(!input.containsKey("answer")) throw bad("请提供答案");
        String answer=str(input,"answer",4000,false);
        if(answer.isEmpty()) db.run("DELETE FROM recitation_followups WHERE recitation_id=? AND prompt_key=?",id,key);
        else db.run("""
            INSERT INTO recitation_followups(recitation_id,prompt_key,answer) VALUES(?,?,?)
            ON DUPLICATE KEY UPDATE answer=?
            """,id,key,answer,answer);
        return new Prompt(key,prompt.question(),answer);
    }

    private List<Prompt> prompts(String id,boolean lock) {
        var recitation=db.row("""
            SELECT version_id,state,assessment_started FROM recitation
            WHERE id=? AND user_id=? AND deleted=FALSE
            """+(lock?" FOR UPDATE":""),id,viewer().id());
        if("DRAFT".equals(recitation.get("state")) && !Store.bool(recitation.get("assessment_started")))
            throw conflict("结束复述后可开始追问训练");
        var answers=new HashMap<String,String>();
        db.list("SELECT prompt_key,answer FROM recitation_followups WHERE recitation_id=?",id)
            .forEach(row->answers.put((String)row.get("prompt_key"),(String)row.get("answer")));
        var prompts=new ArrayList<Prompt>();
        prompts.add(prompt("EXAMPLE","找一个新的具体例子。这个例子用了什么概念？",answers));
        prompts.add(prompt("LIMIT","这个方法在什么情况下不适用？为什么？",answers));
        var points=db.list("SELECT point_text FROM knowledge_point WHERE version_id=? ORDER BY position_no",
            recitation.get("version_id")).stream().map(row->(String)row.get("point_text")).toList();
        for(int index=0;index<points.size();index++)
            prompts.add(prompt("P"+index,"怎样向别人解释「"+points.get(index)+"」？请说明一个作用或理由。",answers));
        return List.copyOf(prompts);
    }
    private Prompt prompt(String key,String question,Map<String,String> answers) {
        return new Prompt(key,question,answers.getOrDefault(key,""));
    }
}
