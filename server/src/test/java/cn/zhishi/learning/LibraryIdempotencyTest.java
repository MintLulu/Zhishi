package cn.zhishi.learning;

import cn.zhishi.account.CurrentUser;
import cn.zhishi.common.Store;
import cn.zhishi.core.Api;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.junit.jupiter.api.Assertions.*;

class LibraryIdempotencyTest {
    private static final String COURSE="11111111-1111-4111-8111-111111111111";
    private static final String CHAPTER="22222222-2222-4222-8222-222222222222";
    private static final String CARD="33333333-3333-4333-8333-333333333333";
    private final MemoryStore db=new MemoryStore();
    private final Library library=new Library(db,null);
    @BeforeEach void login() { login("owner"); }
    private void login(String id) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CurrentUser(id,"STUDENT","ACTIVE",false),null,List.of()));
        db.owner=id;
    }
    @AfterEach void logout() { SecurityContextHolder.clearContext(); }
    private Map<String,Object> courseInput() { return Map.of("id",COURSE,"title","课程","description","说明"); }
    private Map<String,Object> chapterInput() { return Map.of("id",CHAPTER,"title","章节"); }
    private Map<String,Object> cardInput() { return Map.of("id",CARD,"question","问题","answer","答案"); }
    private void seed() {
        db.courses.put(COURSE,new LinkedHashMap<>(Map.of("id",COURSE,"owner_id","owner","title","课程","description","说明","archived",false)));
        db.chapters.put(CHAPTER,new LinkedHashMap<>(Map.of("id",CHAPTER,"course_id",COURSE,"title","章节","archived",false)));
    }
    private void conflict(Runnable work) { assertEquals(409,assertThrows(Api.Problem.class,work::run).status); }

    @Test void repeatedCourseCreationReturnsSameCourse() {
        library.createCourse(courseInput()); library.createCourse(courseInput());
        assertEquals(Set.of(COURSE),db.courses.keySet());
    }
    @Test void repeatedChapterAndCardCreationDoNotDuplicate() {
        seed(); library.addChapter(COURSE,chapterInput());
        library.addCard(CHAPTER,cardInput()); library.addCard(CHAPTER,cardInput());
        assertEquals(Set.of(CHAPTER),db.chapters.keySet()); assertEquals(Set.of(CARD),db.cards.keySet());
    }
    @Test void changedReplayPayloadConflictsWithoutOverwriting() {
        seed(); library.addCard(CHAPTER,cardInput());
        conflict(()->library.createCourse(Map.of("id",COURSE,"title","其他","description","说明")));
        conflict(()->library.addChapter(COURSE,Map.of("id",CHAPTER,"title","其他")));
        conflict(()->library.addCard(CHAPTER,Map.of("id",CARD,"question","问题","answer","其他")));
        assertEquals("答案",db.cards.get(CARD).get("answer"));
    }
    @Test void replayCannotMoveChapterOrCardToAnotherParent() {
        seed(); library.addCard(CHAPTER,cardInput());
        String otherCourse=(String)((Map<?,?>)library.createCourse(Map.of("title","其他"))).get("id");
        String otherChapter=(String)((Map<?,?>)library.addChapter(otherCourse,Map.of("title","其他"))).get("id");
        conflict(()->library.addChapter(otherCourse,chapterInput()));
        conflict(()->library.addCard(otherChapter,cardInput()));
    }
    @Test void foreignIdsCannotBeReused() {
        seed(); library.addCard(CHAPTER,cardInput()); login("foreign");
        conflict(()->library.createCourse(courseInput()));
        String ownCourse=(String)((Map<?,?>)library.createCourse(Map.of("title","我的课程"))).get("id");
        String ownChapter=(String)((Map<?,?>)library.addChapter(ownCourse,Map.of("title","我的章节"))).get("id");
        conflict(()->library.addChapter(ownCourse,chapterInput()));
        conflict(()->library.addCard(ownChapter,cardInput()));
    }
    @Test void oldClientsWithoutIdsStillCreateDistinctItems() {
        String course=(String)((Map<?,?>)library.createCourse(Map.of("title","课程"))).get("id");
        String chapter=(String)((Map<?,?>)library.addChapter(course,Map.of("title","章节"))).get("id");
        library.addCard(chapter,Map.of("question","问题","answer","答案"));
        library.addCard(chapter,Map.of("question","问题","answer","答案"));
        assertEquals(2,db.cards.size());
    }
    @Test void invalidClientIdIsRejected() {
        assertEquals(400,assertThrows(Api.Problem.class,()->library.createCourse(Map.of("id","invalid","title","课程"))).status);
    }

    private static class MemoryStore extends Store {
        String owner="owner";
        final Map<String,Map<String,Object>> courses=new LinkedHashMap<>(),chapters=new LinkedHashMap<>(),cards=new LinkedHashMap<>();
        MemoryStore() { super(null,null); }
        @Override public Optional<Map<String,Object>> find(String sql,Object...args) {
            var rows=sql.contains("library_courses")?courses:sql.contains("library_chapters")?chapters:cards;
            var row=rows.get(args[0]);
            return Optional.ofNullable(row).map(LinkedHashMap::new);
        }
        @Override public Map<String,Object> row(String sql,Object...args) {
            if(sql.contains("app_user")) return Map.of("id",args[0]);
            if(sql.contains("JOIN library_courses")) {
                var ch=chapters.get(args[0]);
                if(ch==null || !owner.equals(courses.get(ch.get("course_id")).get("owner_id"))) throw Api.missing();
                return new LinkedHashMap<>(ch);
            }
            var row=find(sql,args).orElseThrow(Api::missing);
            if(sql.contains("owner_id=?") && !Objects.equals(row.get("owner_id"),args[1])) throw Api.missing();
            return row;
        }
        @Override public int run(String sql,Object...args) {
            Map<String,Map<String,Object>> rows; Map<String,Object> row;
            if(sql.startsWith("INSERT INTO library_courses")) {
                rows=courses; row=new LinkedHashMap<>(Map.of("id",args[0],"owner_id",args[1],"title",args[2],"description",args[3],"archived",false));
            } else if(sql.startsWith("INSERT INTO library_chapters")) {
                rows=chapters; row=new LinkedHashMap<>(Map.of("id",args[0],"course_id",args[1],"title",args[2],"archived",false));
            } else if(sql.startsWith("INSERT INTO library_entries")) {
                rows=cards; row=new LinkedHashMap<>(Map.of("id",args[0],"chapter_id",args[1],"question",args[2],"answer",args[3]));
            } else throw new AssertionError(sql);
            if(rows.putIfAbsent((String)args[0],row)!=null) throw new AssertionError("duplicate insert");
            return 1;
        }
    }
}
