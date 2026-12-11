package cn.zhishi.classes;

import static cn.zhishi.account.AuthController.current;
import static cn.zhishi.common.ApiSupport.*;
import cn.zhishi.account.CurrentUser;
import cn.zhishi.account.Tokens;
import cn.zhishi.common.Store;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ClassService {
    private final Store db;
    public ClassService(Store db) { this.db = db; }

    public List<Map<String, Object>> mine() {
        CurrentUser user = current();
        return db.list("""
            SELECT m.id AS membershipId, u.role AS memberRole, m.state, m.joined_at AS joinedAt,
                   c.id AS classId, c.name AS className
            FROM class_membership m JOIN school_class c ON c.id=m.class_id JOIN app_user u ON u.id=m.user_id
            WHERE m.user_id=? AND m.state='ACTIVE' AND c.status='ACTIVE'
            ORDER BY m.joined_at
            """, user.id()).stream().map(this::membership).toList();
    }

    @Transactional
    public Map<String, Object> join(Map<String, Object> input) {
        CurrentUser user = current();
        if (!user.student() || !user.active()) throw forbidden("仅有效学生可加入班级");
        Object raw = input.get("joinCode");
        if (!(raw instanceof String code) || code.strip().isEmpty()) throw validation("joinCode", "不能为空");
        String normalized = JoinCodes.lookup(code);
        var classroom = db.find("""
            SELECT id,name,join_policy,status FROM school_class WHERE class_code=? FOR UPDATE
            """, normalized);
        if (classroom.isEmpty() || !"ACTIVE".equals(classroom.get().get("status"))
            || !"OPEN".equals(classroom.get().get("join_policy"))) {
            throw forbidden("班级码无效或当前不可加入");
        }
        String classId = "" + classroom.get().get("id");
        var existing = db.find("""
            SELECT id,'STUDENT' AS member_role,state,joined_at FROM class_membership
            WHERE class_id=? AND user_id=? FOR UPDATE
            """, classId, user.id());
        if (existing.isPresent()) {
            if (!"ACTIVE".equals(existing.get().get("state"))) throw forbidden("该成员关系已停用，不能自行恢复");
            return membershipView(existing.get(), classroom.get());
        }
        String membershipId = UUID.randomUUID().toString();
        db.run("""
            INSERT INTO class_membership(id,class_id,user_id,state,join_source)
            VALUES(?,?,?,'ACTIVE','CODE')
            """, membershipId, classId, user.id());
        var created = db.require("SELECT id,'STUDENT' AS member_role,state,joined_at FROM class_membership WHERE id=?", membershipId);
        return membershipView(created, classroom.get());
    }

    private Map<String, Object> membership(Map<String, Object> row) {
        Map<String, Object> classroom = new LinkedHashMap<>();
        classroom.put("id", row.get("classId"));
        classroom.put("name", row.get("className"));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("membershipId", row.get("membershipId"));
        data.put("class", classroom);
        data.put("memberRole", row.get("memberRole"));
        data.put("state", row.get("state"));
        data.put("joinedAt", utc(row.get("joinedAt")));
        return data;
    }

    private Map<String, Object> membershipView(Map<String, Object> membership, Map<String, Object> classroom) {
        Map<String, Object> clazz = new LinkedHashMap<>();
        clazz.put("id", classroom.get("id"));
        clazz.put("name", classroom.get("name"));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("membershipId", membership.get("id"));
        data.put("class", clazz);
        data.put("memberRole", membership.get("member_role") != null ? membership.get("member_role") : membership.get("memberRole"));
        data.put("state", membership.get("state"));
        data.put("joinedAt", utc(membership.get("joined_at") != null ? membership.get("joined_at") : membership.get("joinedAt")));
        return data;
    }

    private static String utc(Object value) {
        if (value instanceof java.sql.Timestamp ts) {
            return DateTimeFormatter.ISO_INSTANT.format(ts.toInstant());
        }
        if (value instanceof Instant instant) return DateTimeFormatter.ISO_INSTANT.format(instant.atOffset(ZoneOffset.UTC));
        return String.valueOf(value);
    }
}
