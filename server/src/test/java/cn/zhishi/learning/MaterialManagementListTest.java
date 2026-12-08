package cn.zhishi.learning;

import cn.zhishi.common.Store;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MaterialManagementListTest {
    @Test void classManagementListsExcludeDeletedButKeepArchivedMaterials() {
        var db=new QueryStore();
        var materials=new Materials(db,null,null);
        var items=materials.classroomMaterials("00000000-0000-0000-0000-000000000010");
        assertTrue(db.managementQuery.contains("m.state<>'DELETED'"));
        assertFalse(db.managementQuery.contains("m.state=?"));
        assertEquals(2,items.size());
        assertEquals(1,items.get(0).get("version"));
        assertEquals(2,items.get(1).get("version"));
    }

    private static final class QueryStore extends Store {
        String managementQuery="";
        QueryStore() { super(null,null); }
        @Override public List<Map<String,Object>> list(String sql,Object...args) {
            if (sql.contains("FROM material m")) {
                managementQuery=sql;
                return List.of(
                    new HashMap<>(Map.of("id","active","versionId","active-v1","versionNo",1,"version",1,
                        "materialState","ACTIVE","archived",false)),
                    new HashMap<>(Map.of("id","archived","versionId","archived-v2","versionNo",2,"version",2,
                        "materialState","ARCHIVED","archived",true)));
            }
            return List.of();
        }
    }
}
