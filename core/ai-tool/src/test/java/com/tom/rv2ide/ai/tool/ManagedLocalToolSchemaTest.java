package com.tom.rv2ide.ai.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tom.rv2ide.ai.tool.api.ToolNames;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

/** 本机模型精简版只改说明文字：工具名、参数、类型、必填项和权限属性都与默认版一致。 */
class ManagedLocalToolSchemaTest {
  @Test void grepCompactKeepsSchemaShape() throws Exception {
    assertSameShape(new GrepTool(), GrepTool.forManagedLocal(null));
  }

  @Test void fileEditCompactKeepsSchemaShape() throws Exception {
    assertSameShape(new FileEditTool(), FileEditTool.forManagedLocal());
  }

  @Test void whitelistCoversOnlyProjectFileTools() {
    for (String name : new String[] {ToolNames.FILE_READ, ToolNames.FILE_WRITE, ToolNames.FILE_EDIT,
        ToolNames.GLOB, ToolNames.GREP, ToolNames.LIST_DIR}) {
      assertTrue(ToolNames.isManagedLocalTool(name), name);
    }
    for (String name : new String[] {"shell_execute", "file_delete", "web_fetch", "tool_search", "", null}) {
      assertFalse(ToolNames.isManagedLocalTool(name), String.valueOf(name));
    }
  }

  private static void assertSameShape(BaseTool standard, BaseTool local) throws Exception {
    assertEquals(standard.getName(), local.getName());
    assertEquals(standard.getCategory(), local.getCategory());
    assertEquals(standard.needsConfirmation(), local.needsConfirmation());
    assertEquals(standard.isAllowedInReadonlyMode(), local.isAllowedInReadonlyMode());
    assertEquals(standard.shouldRecordDiff(), local.shouldRecordDiff());
    JSONObject full = standard.toJson();
    JSONObject compact = local.toJson();
    assertTrue(compact.toString().length() < full.toString().length() * 2 / 3, compact.toString());
    JSONObject function = full.getJSONObject("function");
    function.put("description", local.getDescription());
    JSONObject fields = function.getJSONObject("parameters").getJSONObject("properties");
    for (String key : fields.keySet()) {
      assertTrue(fields.getJSONObject(key).has("description"), key);
      fields.getJSONObject(key).remove("description");
    }
    assertTrue(full.similar(compact), "精简版必须保留工具名、全部参数、类型和必填项");
  }
}
