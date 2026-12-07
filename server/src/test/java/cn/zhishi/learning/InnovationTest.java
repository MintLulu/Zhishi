package cn.zhishi.learning;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InnovationTest {
    private final ExpressionAnalysis analysis=new ExpressionAnalysis();

    @Test void diffTracksAllFourStructureTransitions() {
        var before=new ExpressionAnalysis.Result(List.of(
            new ExpressionAnalysis.Signal("DEFINITION",false),
            new ExpressionAnalysis.Signal("REASON",true),
            new ExpressionAnalysis.Signal("EXAMPLE",true)),List.of());
        var after=new ExpressionAnalysis.Result(List.of(
            new ExpressionAnalysis.Signal("DEFINITION",true),
            new ExpressionAnalysis.Signal("REASON",true),
            new ExpressionAnalysis.Signal("EXAMPLE",false)),List.of());
        assertEquals(List.of("GAINED","KEPT","REGRESSED"),
            Reviews.diff(before,after).structure().stream().map(Reviews.StructureEvolution::status).toList());
        assertEquals("MISSING",Reviews.diff(analysis.analyze("",List.of()),analysis.analyze("",List.of()))
            .structure().getFirst().status());
    }

    @Test void keywordDiffUsesUnionAndExpansionLevels() {
        var before=new ExpressionAnalysis.Result(List.of(),List.of(
            new ExpressionAnalysis.Keyword("缓存","NOT_FOUND"),
            new ExpressionAnalysis.Keyword("命中","MENTIONED"),
            new ExpressionAnalysis.Keyword("回退","EXPANSION_CUE")));
        var after=new ExpressionAnalysis.Result(List.of(),List.of(
            new ExpressionAnalysis.Keyword("缓存","MENTIONED"),
            new ExpressionAnalysis.Keyword("命中","EXPANSION_CUE"),
            new ExpressionAnalysis.Keyword("回退","MENTIONED"),
            new ExpressionAnalysis.Keyword("新词","EXPANSION_CUE")));
        assertEquals(List.of("IMPROVED","IMPROVED","REGRESSED","IMPROVED"),
            Reviews.diff(before,after).keywords().stream().map(Reviews.KeywordEvolution::status).toList());
    }

    @Test void incompleteComparisonDoesNotInventProgress() {
        assertFalse(Reviews.diff(null,analysis.analyze("例如缓存可以复用热点数据",List.of())).comparable());
        assertTrue(Reviews.diff(null,null).structure().isEmpty());
        assertTrue(Reviews.diff(analysis.analyze("",List.of()),null).keywords().isEmpty());
    }

    @Test void missedPointsComeFirstWithoutChangingStablePointKeys() {
        var points=List.of(point("掌握概念","MASTERED"),point("尚未自评",null),
            point("存疑概念","UNSURE"),point("遗漏概念","MISSED"));
        var prompts=FollowUp.generate(analysis.analyze("",List.of()),points,Map.of(),false);
        assertEquals(List.of("P3","P2","P1","P0"),
            prompts.stream().filter(p->p.key().startsWith("P")).map(FollowUp.Prompt::key).toList());
        assertEquals("自评遗漏",prompts.stream().filter(p->p.key().equals("P3")).findFirst().orElseThrow().reason());
    }

    @Test void missingStructureAndTwoKeywordPromptsAreTargeted() {
        var insight=analysis.analyze("缓存 命中 置换",List.of("缓存","命中","置换"));
        var prompts=FollowUp.generate(insight,List.of(),Map.of(),true);
        assertEquals(List.of("EXAMPLE","REASON","DEF"),prompts.subList(0,3).stream().map(FollowUp.Prompt::key).toList());
        assertEquals(2,prompts.stream().filter(p->p.key().matches("K[01]")).count());
        assertTrue(prompts.stream().allMatch(p->p.key().length()<=10&&p.key().matches("[A-Za-z0-9]+")));
        assertTrue(FollowUp.generate(insight,List.of(),Map.of(),false).stream().noneMatch(p->p.key().startsWith("K")));
    }

    @Test void savedAnswersSurviveDisappearingDynamicQuestions() {
        var answers=Map.of("DEF","旧定义答案","K1","旧关键词答案","P99","旧知识点答案","EXAMPLE","已存举例");
        var complete=analysis.analyze("缓存是一种复用数据的方法，因为可以减少访问成本。例如缓存热点页面。",List.of("缓存"));
        var prompts=FollowUp.generate(complete,List.of(),answers,true);
        for(var entry:answers.entrySet())
            assertEquals(entry.getValue(),prompts.stream().filter(p->p.key().equals(entry.getKey())).findFirst().orElseThrow().answer());
        assertEquals(prompts.size(),prompts.stream().map(FollowUp.Prompt::key).distinct().count());
    }

    @Test void pointKeysStayShortAtSupportedMaximum() {
        var points=java.util.stream.IntStream.range(0,100).mapToObj(i->point("知识点"+i,"MISSED")).toList();
        assertTrue(FollowUp.generate(analysis.analyze("",List.of()),points,Map.of(),true).stream()
            .allMatch(p->p.key().length()<=10&&p.key().chars().allMatch(c->c<128)));
    }

    @Test void keywordFollowUpKeysRemainBoundToOriginalKeywordIndex() {
        var insight=analysis.analyze("缓存是指临时保存数据。命中 置换",List.of("缓存","命中","置换"));
        var prompts=FollowUp.generate(insight,List.of(),Map.of(),true);
        assertEquals(List.of("K1","K2"),
            prompts.stream().map(FollowUp.Prompt::key).filter(key->key.startsWith("K")).toList());
    }

    @Test void comparisonUsesHintSnapshotsAndBlocksChallengeKeywordLeak() {
        var db=new cn.zhishi.common.Store(null,null) {
            @Override public Map<String,Object> row(String sql,Object...args) {
                assertTrue(sql.contains("owner_id=?"));
                assertEquals("owner",args[1]);
                return new java.util.HashMap<>(Map.of("id","review","point","缓存","state","MASTERED"));
            }
            @Override public java.util.Optional<Map<String,Object>> find(String sql,Object...args) {
                assertTrue(sql.contains("r.user_id=?"));
                assertEquals("owner",args[1]);
                return java.util.Optional.of(Map.of("id","recitation","versionId","version","version",1,
                    "mode","HINT","keywordSnapshot","snap",
                    "text",sql.contains("h.action='PRACTICE'")?"缓存是指临时保存数据。例如缓存热点网页。":"缓存",
                    "rating","UNSURE","created","2026-12-02"));
            }
            @Override public List<String> listJson(Object value) {
                assertEquals("snap",value);
                return List.of("热点");
            }
            @Override public List<Map<String,Object>> list(String sql,Object...args) {
                fail("comparison must use frozen keyword_snapshot instead of mutable student_keyword: "+sql);
                return List.of();
            }
        };
        login();
        try {
            var result=(Map<?,?>)new Reviews(db,"Asia/Shanghai",analysis,null).comparison("review");
            assertTrue(result.containsKey("task"));
            for(String field:List.of("initial","latest")) {
                var snapshot=(Map<?,?>)result.get(field);
                assertEquals("recitation",snapshot.get("id"));
                assertEquals("UNSURE",snapshot.get("rating"));
                assertFalse(snapshot.containsKey("keywordSnapshot"));
                var insight=(ExpressionAnalysis.Result)snapshot.get("analysis");
                assertEquals(List.of("热点","缓存"),insight.keywords().stream().map(ExpressionAnalysis.Keyword::word).toList());
            }
            var diff=(Reviews.Diff)result.get("diff");
            assertTrue(diff.comparable());
            assertEquals(List.of("热点","缓存"),diff.keywords().stream().map(Reviews.KeywordEvolution::word).toList());
        } finally {org.springframework.security.core.context.SecurityContextHolder.clearContext();}
    }

    @Test void challengeComparisonNeverLeaksPrivateHintKeywords() {
        var db=new cn.zhishi.common.Store(null,null) {
            @Override public Map<String,Object> row(String sql,Object...args) {
                return new java.util.HashMap<>(Map.of("id","review","point","缓存","state","PENDING","due","2099-12-31"));
            }
            @Override public java.util.Optional<Map<String,Object>> find(String sql,Object...args) {
                boolean practice=sql.contains("h.action='PRACTICE'");
                return java.util.Optional.of(Map.of("id",practice?"p1":"d1","versionId","version","version",1,
                    "mode",practice?"CHALLENGE":"HINT","keywordSnapshot","secret-snap",
                    "text",practice?"缓存是指临时保存数据。例如复用热点数据。":"缓存",
                    "rating","UNSURE","created","2026-12-02"));
            }
            @Override public List<String> listJson(Object value) { return List.of("绝密提示词","热点"); }
        };
        login();
        try {
            var result=(Map<?,?>)new Reviews(db,"Asia/Shanghai",analysis,null).comparison("review");
            var latest=(Map<?,?>)result.get("latest");
            var latestWords=((ExpressionAnalysis.Result)latest.get("analysis")).keywords().stream()
                .map(ExpressionAnalysis.Keyword::word).toList();
            assertEquals(List.of("缓存"),latestWords);
            var diff=(Reviews.Diff)result.get("diff");
            assertTrue(diff.comparable());
            assertEquals(List.of("缓存"),diff.keywords().stream().map(Reviews.KeywordEvolution::word).toList());
        } finally {org.springframework.security.core.context.SecurityContextHolder.clearContext();}
    }

    @Test void followUpEndpointUsesAssessmentsSnapshotAndKeepsReasonOnSave() {
        var db=new cn.zhishi.common.Store(null,null) {
            @Override public Map<String,Object> row(String sql,Object...args) {
                assertEquals("owner",args[1]);
                return Map.of("version_id","version","state","COMPLETED","assessment_started",true,
                    "body","缓存","mode","HINT","keyword_snapshot","snapshot");
            }
            @Override public List<String> listJson(Object value) {return List.of("缓存");}
            @Override public List<Map<String,Object>> list(String sql,Object...args) {
                if(sql.contains("FROM recitation_followups"))return List.of(Map.of("prompt_key","P99","answer","历史答案"));
                assertTrue(sql.contains("LEFT JOIN self_assessment"));
                assertEquals(List.of("record","version"),List.of(args));
                return List.of(point("当前概念","MISSED"));
            }
            @Override public int run(String sql,Object...args) {
                assertEquals(List.of("record","P0","怎样向别人解释「当前概念」？请说明一个作用或理由。","补充答案","补充答案"),List.of(args));
                return 1;
            }
        };
        login();
        try {
            var source=new Materials(null,null,null) {
                @Override public boolean accessible(String versionId) { return true; }
            };
            var followUp=new FollowUp(db,analysis,source);
            assertTrue(followUp.questions("record").stream().anyMatch(prompt->prompt.key().equals("K0")));
            assertEquals("历史答案",followUp.questions("record").stream().filter(prompt->prompt.key().equals("P99")).findFirst().orElseThrow().answer());
            var saved=followUp.save("record","P0",Map.of("answer","补充答案"));
            assertEquals("自评遗漏",saved.reason());
            assertEquals("补充答案",saved.answer());
        } finally {org.springframework.security.core.context.SecurityContextHolder.clearContext();}
    }

    private static void login() {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                new cn.zhishi.account.CurrentUser("owner","STUDENT","ACTIVE",false),null,List.of()));
    }

    private static Map<String,Object> point(String text,String rating) {
        var point=new java.util.HashMap<String,Object>();
        point.put("point_text",text);
        point.put("rating",rating);
        return point;
    }
}
