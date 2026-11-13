// GENERATED FILE - do not edit by hand.
// Sources:  schema-fixture.json (runtime reflection of @deepseek-ai/dsh-tool-vscreen)
//           src/parameters.json, src/descriptions.json, src/endpoints.json
// Generator: build.mjs
//
// Tool ids, parameters and output schemas are what the reference package's own apply() passed to defineTool.
// Deferred tools (present in the fixture, absent here): none.

export const TOOL_CONTRACT = [
  {
    id: "android_vscreen_create",
    endpoint: "/vscreen/create",
    description: "创建一块独立于主屏的真正虚拟屏（createVirtualDisplay）。之后用 android_vscreen_launch 把 App 启动到虚拟屏，用 android_vscreen_see 看虚拟屏画面，用 android_vscreen_tap/swipe/key 在虚拟屏上操作，用户可在悬浮窗实时看到虚拟屏。适合游戏/无控件界面（如 Unity）或想不打扰主屏地运行自动化任务。需要 root 或 Shizuku 特权 + Android 11+。首次调用会自动启动虚拟屏服务。**尺寸固定为手机比例 9:16（竖屏）或 16:9（横屏）**：用 orientation 指定即可（portrait/landscape），也可以传 width/height 表示方向（宽>高=横屏），服务端会把尺寸归一化到 9:16/16:9，不会出现 19:9 这类怪比例。切换横竖屏需先 android_vscreen_close 再 create。",
    parameters: {"orientation":{"oneOf":[{"type":"string"},{"type":"number"}],"description":"朝向：portrait（9:16 竖屏，默认）/ landscape（16:9 横屏），也接受 0=竖屏、1=横屏；不传则按 width/height 判断"},"width":{"type":"number","description":"可选。虚拟屏宽度（px），仅用于表示方向（宽>高=横屏）；实际尺寸归一化为 9:16/16:9"},"height":{"type":"number","description":"可选。虚拟屏高度（px），仅用于表示方向（高>宽=竖屏）；实际尺寸归一化为 9:16/16:9"},"dpi":{"type":"number","description":"虚拟屏密度（dpi），缺省 420"}},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"displayId\":{\"type\":\"number\"},\"width\":{\"type\":\"number\"},\"height\":{\"type\":\"number\"},\"dpi\":{\"type\":\"number\"},\"orientation\":{\"type\":\"string\"},\"reused\":{\"type\":\"boolean\"},\"hint\":{\"type\":\"string\"}}}",
    requiresPrivilege: true,
    operationModel: "single",
    operations: [],
    subOperations: [],
    primaryOperation: null,
  },
  {
    id: "android_vscreen_status",
    endpoint: "/vscreen/status",
    description: "查询当前虚拟屏状态（displayId/尺寸/是否运行）。",
    parameters: {},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"displayId\":{\"type\":\"number\"},\"width\":{\"type\":\"number\"},\"height\":{\"type\":\"number\"},\"running\":{\"type\":\"boolean\"},\"hasFrame\":{\"type\":\"boolean\"}}}",
    requiresPrivilege: true,
    operationModel: "single",
    operations: [],
    subOperations: [],
    primaryOperation: null,
  },
  {
    id: "android_vscreen_launch",
    endpoint: "/vscreen/launch",
    description: "把应用启动到指定虚拟屏。app 参数填应用包名（如 com.tencent.mm），或应用显示名会尝试解析包名。启动成功后该应用只显示在虚拟屏上，主屏不变，且用户可在悬浮窗看到。返回 package/component/displayId，并用启动前后的虚拟屏截图对比给出 compared/screenChanged：screenChanged=false 表示命令成功但画面没变（目标 app 可能不支持副屏，如起来即退出的 SplashActivity）。",
    parameters: {"app":{"type":"string","description":"应用包名或应用名"}},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['app']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"package\":{\"type\":\"string\"},\"component\":{\"type\":\"string\"},\"launchedActivity\":{\"type\":\"string\"},\"displayId\":{\"type\":\"number\"},\"compared\":{\"type\":\"boolean\"},\"screenChanged\":{\"type\":\"boolean\"},\"waitedMs\":{\"type\":\"number\"},\"hint\":{\"type\":\"string\"}}}",
    requiresPrivilege: true,
    operationModel: "single",
    operations: [],
    subOperations: [],
    primaryOperation: null,
  },
  {
    id: "android_vscreen_tap",
    endpoint: "/vscreen/tap",
    description: "在虚拟屏上点击（绝对像素坐标，来自 android_vscreen_see 截图 ×scaleX/Y）。",
    parameters: {"x":{"type":"number","description":"点击 x"},"y":{"type":"number","description":"点击 y"}},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['x', 'y']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"}}}",
    requiresPrivilege: true,
    operationModel: "single",
    operations: [],
    subOperations: [],
    primaryOperation: null,
  },
  {
    id: "android_vscreen_swipe",
    endpoint: "/vscreen/swipe",
    description: "在虚拟屏上滑动（绝对像素坐标，起点→终点）。",
    parameters: {"x1":{"type":"number","description":"起点 x"},"y1":{"type":"number","description":"起点 y"},"x2":{"type":"number","description":"终点 x"},"y2":{"type":"number","description":"终点 y"},"durationMs":{"type":"number","description":"滑动时长毫秒（缺省 300）"}},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['x1', 'y1', 'x2', 'y2']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"}}}",
    requiresPrivilege: true,
    operationModel: "single",
    operations: [],
    subOperations: [],
    primaryOperation: null,
  },
  {
    id: "android_vscreen_key",
    endpoint: "/vscreen/key",
    description: "向虚拟屏发送按键。key 取值：back / home / enter / menu / volume_up / volume_down / app_switch；也接受 KEYCODE_BACK、BACK、4 等别名写法。",
    parameters: {"key":{"oneOf":[{"type":"string"},{"type":"number"}],"description":"back/home/enter/menu/volume_up/volume_down/app_switch（也接受 KEYCODE_BACK 这类写法或键码 4）"}},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['key']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"key\":{\"type\":\"string\"},\"keycode\":{\"type\":\"number\"},\"accepted\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}}}",
    requiresPrivilege: true,
    operationModel: "single",
    operations: [],
    subOperations: [],
    primaryOperation: null,
  },
  {
    id: "android_vscreen_close",
    endpoint: "/vscreen/close",
    description: "关闭/销毁虚拟屏（释放虚拟屏与抓帧器），虚拟屏上的应用回到主屏。",
    parameters: {},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"}}}",
    requiresPrivilege: true,
    operationModel: "single",
    operations: [],
    subOperations: [],
    primaryOperation: null,
  },
];

export const TOOL_IDS = TOOL_CONTRACT.map((t) => t.id);

/** Port the App's capability server listens on, measured from the reference package. */
export const TRANSPORT = {
  portEnv: "APP_NOTIFY_PORT",
  portDefault: 3081,
  envelope: "get",
};

/** Tool ids the reference declares but MCA does not register yet, each with the concrete reason. */
export const DEFERRED = {};

/** The privilege predicate the reference gates its roster on: ROOT_AVAILABLE / SHIZUKU_AVAILABLE. */
export const PRIVILEGE = { env: ["ROOT_AVAILABLE", "SHIZUKU_AVAILABLE"] };
