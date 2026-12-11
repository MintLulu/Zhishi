package cn.zhishi.admin;

import cn.zhishi.account.CredentialsIssuer;
import cn.zhishi.account.DisplayNames;
import cn.zhishi.account.Tokens;
import cn.zhishi.common.Store;
import cn.zhishi.common.ApiSupport.ApiProblem;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import static cn.zhishi.account.Security.viewer;
import static cn.zhishi.common.ApiSupport.forbidden;
import static cn.zhishi.core.Api.bad;

@RestController
@RequestMapping("/api/v1/admin")
public class AccountImport {
    private static final int MAX_ROWS = 200;
    private final Store db;
    private final CredentialsIssuer credentials;
    private final TransactionTemplate transactions;

    public AccountImport(Store db, CredentialsIssuer credentials, PlatformTransactionManager transactionManager) {
        this.db = db;
        this.credentials = credentials;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @PostMapping("/admins/import")
    public Map<String, Object> importTeachers(@RequestBody Map<String, Object> input) {
        return importAccounts(input, "TEACHER", "ADMIN_IMPORT");
    }

    @PostMapping("/global/students/import")
    public Map<String, Object> importStudents(@RequestBody Map<String, Object> input) {
        return importAccounts(input, "STUDENT", "STUDENT_IMPORT");
    }

    private Map<String, Object> importAccounts(Map<String, Object> input, String fixedRole, String auditAction) {
        if (!"ADMIN".equals(viewer().role())) throw forbidden("仅超级管理员可批量导入账号");
        if (!(input.get("rows") instanceof List<?> rawRows) || rawRows.isEmpty() || rawRows.size() > MAX_ROWS) {
            throw bad("导入行数须在 1 至 " + MAX_ROWS + " 之间");
        }
        Set<String> seenAccounts = new HashSet<>();
        List<Map<String, Object>> results = new ArrayList<>(rawRows.size());
        int succeeded = 0;

        for (int i = 0; i < rawRows.size(); i++) {
            Object raw = rawRows.get(i);
            if (!(raw instanceof Map<?, ?> rowMap)) {
                results.add(itemResult(i + 2, "", "", List.of(), false, "行数据格式无效"));
                continue;
            }
            int rowNo = rowMap.get("rowNo") instanceof Number n ? n.intValue() : (i + 2);
            String account = rowMap.get("account") instanceof String s ? s.strip() : "";
            String displayName = rowMap.get("displayName") instanceof String s ? s.strip() : "";
            List<String> classCodes;
            try {
                classCodes = parseClassCodes(rowMap.get("classCodes"));
            } catch (ApiProblem problem) {
                results.add(itemResult(rowNo, account, displayName, List.of(), false, problem.getMessage()));
                continue;
            }

            if (account.isEmpty()) {
                results.add(itemResult(rowNo, account, displayName, classCodes, false, "用户名不能为空"));
                continue;
            }
            if (account.length() > 254) {
                results.add(itemResult(rowNo, account, displayName, classCodes, false, "用户名长度不能超过 254 个字符"));
                continue;
            }
            if (displayName.isEmpty()) {
                results.add(itemResult(rowNo, account, displayName, classCodes, false, "昵称不能为空"));
                continue;
            }
            if (displayName.length() > 80) {
                results.add(itemResult(rowNo, account, displayName, classCodes, false, "昵称长度不能超过 80 个字符"));
                continue;
            }
            try {
                DisplayNames.require(displayName, fixedRole);
            } catch (RuntimeException e) {
                results.add(itemResult(rowNo, account, displayName, classCodes, false, e.getMessage()));
                continue;
            }
            String norm;
            try {
                norm = Tokens.requireAccount(account);
            } catch (RuntimeException e) {
                results.add(itemResult(rowNo, account, displayName, classCodes, false, e.getMessage()));
                continue;
            }
            if (!seenAccounts.add(norm)) {
                results.add(itemResult(rowNo, account, displayName, classCodes, false, "文件内存在重复用户名"));
                continue;
            }

            Map<String, Object> outcome = importOneRow(rowNo, account, norm, displayName, classCodes, fixedRole);
            if (Boolean.TRUE.equals(outcome.get("success"))) succeeded++;
            results.add(outcome);
        }

        final int okCount = succeeded;
        final int failed = results.size() - okCount;
        try {
            transactions.execute(status -> {
                db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'USER',NULL,?,NULL,?)",
                    viewer().id(), auditAction,
                    "批量导入" + ("TEACHER".equals(fixedRole) ? "教师" : "学生") + "：成功 " + okCount + " 条，失败 " + failed + " 条",
                    failed == 0 ? "SUCCESS" : (okCount > 0 ? "SUCCESS" : "FAILED"));
                return null;
            });
        } catch (RuntimeException error) {
            // Never report a fully successful import when its audit record failed.
            throw error;
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", results.size());
        summary.put("succeeded", succeeded);
        summary.put("failed", failed);
        summary.put("items", results);
        return summary;
    }

    private Map<String, Object> importOneRow(int rowNo, String account, String norm, String displayName,
                                             List<String> classCodes, String fixedRole) {
        try {
            return transactions.execute(status -> {
                List<String> resolvedClassIds = new ArrayList<>();
                for (String code : classCodes) {
                    var found = db.find("SELECT id,status FROM school_class WHERE class_code=? AND status<>'DELETED' FOR UPDATE", code);
                    if (found.isEmpty()) {
                        status.setRollbackOnly();
                        return itemResult(rowNo, account, displayName, classCodes, false, "班级编号不存在：" + code);
                    }
                    if (!"ACTIVE".equals(found.get().get("status"))) {
                        status.setRollbackOnly();
                        return itemResult(rowNo, account, displayName, classCodes, false, "班级已禁用，不能新增成员：" + code);
                    }
                    String cid = "" + found.get().get("id");
                    if (!resolvedClassIds.contains(cid)) resolvedClassIds.add(cid);
                }

                String userId = UUID.randomUUID().toString();
                var issued = credentials.issue();
                try {
                    db.run("INSERT INTO app_user(id,account_norm,display_name,password_hash,password_setup_digest,role,status,must_change_password) VALUES(?,?,?,?,?,?,'ACTIVE',TRUE)",
                        userId, norm, displayName, issued.passwordHash(), issued.setupDigest(), fixedRole);
                } catch (DataIntegrityViolationException e) {
                    status.setRollbackOnly();
                    return itemResult(rowNo, account, displayName, classCodes, false, "账号已存在，未覆盖原数据");
                }

                for (String classId : resolvedClassIds) {
                    db.run("""
                        INSERT INTO class_membership(id,class_id,user_id,state,join_source)
                        VALUES(?,?,?,'ACTIVE','IMPORT')
                        ON DUPLICATE KEY UPDATE state='ACTIVE',join_source='IMPORT'
                        """, UUID.randomUUID().toString(), classId, userId);
                }
                db.run("INSERT INTO audit(actor_id,action,target_type,target_id,reason,class_id,result) VALUES(?,?,'USER',?,?,NULL,'SUCCESS')",
                    viewer().id(), fixedRole + "_IMPORT_ROW", userId, "导入账号 " + account);
                return itemResult(rowNo, account, displayName, classCodes, true,
                    resolvedClassIds.isEmpty() ? "导入成功" : "导入成功（已加入 " + resolvedClassIds.size() + " 个班级）",
                    issued.setupToken());
            });
        } catch (RuntimeException error) {
            return itemResult(rowNo, account, displayName, classCodes, false, "导入失败，请检查数据后重试");
        }
    }

    private static List<String> parseClassCodes(Object raw) {
        if (raw == null) return List.of();
        List<String> values = new ArrayList<>();
        if (raw instanceof String s) values.add(s);
        else if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof String)) throw bad("班级编号字段必须是字符串或字符串列表");
                values.add((String)item);
            }
        } else throw bad("班级编号字段格式无效");
        List<String> out = new ArrayList<>();
        for (String value : values) {
            if (value.isBlank()) continue;
            for (String part : value.split("[,，、;；\\s]+", -1)) {
                String code = part.strip().toUpperCase();
                if (code.isEmpty()) throw bad("班级编号不能为空");
                if (!out.contains(code)) out.add(code);
            }
        }
        return out;
    }

    private static Map<String, Object> itemResult(int rowNo, String account, String displayName,
                                                  List<String> classCodes, boolean success, String message) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("rowNo", rowNo);
        map.put("account", account);
        map.put("displayName", displayName);
        map.put("classCodes", classCodes);
        map.put("success", success);
        map.put("message", message);
        return map;
    }

    private static Map<String, Object> itemResult(int rowNo, String account, String displayName,
                                                   List<String> classCodes, boolean success, String message, String setupToken) {
        Map<String, Object> map = itemResult(rowNo, account, displayName, classCodes, success, message);
        if (setupToken != null) map.put("setupToken", setupToken);
        return map;
    }
}
