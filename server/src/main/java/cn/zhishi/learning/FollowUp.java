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
    public record Prompt(String key,String question,String answer,String reason) {}
    private final Store db;
    private final ExpressionAnalysis analysis;
    private final Materials materials;
    public FollowUp(Store db,ExpressionAnalysis analysis,Materials materials) {
        this.db=db; this.analysis=analysis; this.materials=materials;
    }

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
        db.run("""
            INSERT INTO recitation_followups(recitation_id,prompt_key,prompt,answer) VALUES(?,?,?,?)
            ON DUPLICATE KEY UPDATE answer=?
            """,id,key,prompt.question(),answer.isEmpty()?null:answer,answer.isEmpty()?null:answer);
        return new Prompt(key,prompt.question(),answer,prompt.reason());
    }

    private List<Prompt> prompts(String id,boolean lock) {
        var recitation=db.row("""
            SELECT version_id,state,assessment_started,body,mode,keyword_snapshot,f3_flow FROM recitation
            WHERE id=? AND user_id=? AND deleted=FALSE
            """+(lock?" FOR UPDATE":""),id,viewer().id());
        if("DRAFT".equals(recitation.get("state")) && !Store.bool(recitation.get("assessment_started")))
            throw conflict("结束复述后可开始追问训练");
        if (!materials.accessible((String)recitation.get("version_id"))) return List.of();
        if (Recitations.F3_FLOW.equals(recitation.get("f3_flow"))) {
            return db.list("""
                SELECT prompt_key,prompt,answer FROM recitation_followups WHERE recitation_id=? ORDER BY prompt_key
                """,id).stream().map(row -> new Prompt((String)row.get("prompt_key"),(String)row.get("prompt"),
                    Objects.toString(row.get("answer"),""),"AI 追问")).toList();
        }
        var answers=new HashMap<String,String>();
        db.list("SELECT prompt_key,answer FROM recitation_followups WHERE recitation_id=?",id)
            .forEach(row->answers.put((String)row.get("prompt_key"),Objects.toString(row.get("answer"),"")));
        var points=db.list("""
            SELECT p.point_text,a.rating
            FROM knowledge_point p LEFT JOIN self_assessment a
              ON a.knowledge_point_id=p.id AND a.recitation_id=?
            WHERE p.version_id=? ORDER BY p.position_no
            """,id,recitation.get("version_id"));
        boolean hint="HINT".equals(recitation.get("mode"));
        var insight=analysis.analyze(Objects.toString(recitation.get("body"),""),
            hint?db.listJson(recitation.get("keyword_snapshot")):List.of());
        return generate(insight,points,answers,hint);
    }

    static List<Prompt> generate(ExpressionAnalysis.Result insight,List<Map<String,Object>> points,
                                 Map<String,String> answers,boolean hint) {
        var prompts=new LinkedHashMap<String,Prompt>();
        for(String kind:List.of("EXAMPLE","REASON","DEFINITION")) {
            if(insight.structure().stream().noneMatch(signal -> signal.kind().equals(kind) && signal.detected())) {
                switch(kind) {
                    case "EXAMPLE" -> add(prompts,"EXAMPLE","找一个新的具体例子。这个例子用了什么概念？","体检未识别举例",answers);
                    case "REASON" -> add(prompts,"REASON","这个过程为什么发生，或按什么步骤运作？","体检未识别原因或过程",answers);
                    case "DEFINITION" -> add(prompts,"DEF","用自己的话定义核心概念，它的本质是什么？","体检未识别定义",answers);
                    default -> throw new IllegalStateException(kind);
                }
            }
        }
        if(hint) {
            int emitted=0;
            for(int index=0;index<insight.keywords().size() && emitted<2;index++) {
                var keyword=insight.keywords().get(index);
                if(!"EXPANSION_CUE".equals(keyword.use())) {
                    add(prompts,"K"+index,"请展开解释「"+keyword.word()+"」，补充作用、原因或例子。",
                        "NOT_FOUND".equals(keyword.use())?"关键词尚未提及":"关键词待展开",answers);
                    emitted++;
                }
            }
        }
        // Keep P keys tied to original material order, even when priority changes.
        var pointPrompts=new ArrayList<Prompt>();
        for(int index=0;index<points.size();index++) {
            var point=points.get(index);
            String reason=switch(String.valueOf(point.get("rating"))) {
                case "MISSED" -> "自评遗漏";
                case "UNSURE" -> "自评存疑";
                case "MASTERED" -> "巩固已掌握";
                default -> "尚未自评";
            };
            String key="P"+index;
            pointPrompts.add(new Prompt(key,"怎样向别人解释「"+point.get("point_text")+"」？请说明一个作用或理由。",
                answers.getOrDefault(key,""),reason));
        }
        pointPrompts.sort(Comparator.comparingInt(prompt -> switch(prompt.reason()) {
            case "自评遗漏" -> 0;
            case "自评存疑" -> 1;
            case "尚未自评" -> 2;
            default -> 3;
        }));
        pointPrompts.forEach(prompt -> prompts.put(prompt.key(),prompt));
        if(!prompts.containsKey("EXAMPLE"))
            add(prompts,"EXAMPLE","找一个新的具体例子。这个例子用了什么概念？","巩固举例",answers);
        add(prompts,"LIMIT","这个方法在什么情况下不适用？为什么？","检验适用边界",answers);
        // Previously saved dynamic prompts remain addressable after assessment or analysis changes.
        answers.keySet().stream().sorted().filter(key -> !prompts.containsKey(key)).forEach(key ->
            add(prompts,key,"继续补充这条历史追问的答案。","历史追问，保留已存答案",answers));
        return List.copyOf(prompts.values());
    }

    private static void add(Map<String,Prompt> prompts,String key,String question,String reason,Map<String,String> answers) {
        prompts.put(key,new Prompt(key,question,answers.getOrDefault(key,""),reason));
    }
}
