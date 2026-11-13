// GENERATED FILE - do not edit by hand.
// Sources:  schema-fixture.json (runtime reflection of @deepseek-ai/dsh-tool-android)
//           src/parameters.json, src/descriptions.json, src/endpoints.json
// Generator: build.mjs
//
// Tool ids, parameters and output schemas are what the reference package's own apply() passed to defineTool.
// Deferred tools (present in the fixture, absent here): android_package, android_app.

export const TOOL_CONTRACT = [
  {
    id: "android_usage",
    endpoint: "/usage",
    description: "查询手机各应用的使用时长（UsageStats）：返回最近 N 天每个应用的前台使用时长（毫秒/分钟），按时长降序。可用于回答「今天/本周哪些应用用得最多」「某应用用了多久」等问题。App 需已授予「使用情况访问」权限。",
    parameters: {"days":{"type":"number","description":"查询最近几天（默认 1，上限 30）"}},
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
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"days\":{\"type\":\"number\"},\"count\":{\"type\":\"number\"},\"apps\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"pkg\":{\"type\":\"string\"},\"name\":{\"type\":\"string\"},\"ms\":{\"type\":\"number\"},\"min\":{\"type\":\"number\"}}}}}}",
    requiresPrivilege: false,
    operationModel: "single",
    operations: [],
    subOperations: [],
    primaryOperation: null,
  },
  {
    id: "android_overlay",
    endpoint: "/overlay",
    description: "控制 DeepSeek Harness 的小鲸鱼悬浮窗：show=显示悬浮窗（小鲸鱼图标，点击展开引擎状态面板）；hide=隐藏；status=查询悬浮窗与引擎运行状态。需已授予悬浮窗权限。",
    parameters: {"action":{"type":"string","description":"show=显示悬浮窗；hide=隐藏；status=查询状态","enum":["show","hide","status"]}},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['action']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"running\":{\"type\":\"boolean\"},\"engineUp\":{\"type\":\"boolean\"},\"granted\":{\"type\":\"boolean\"},\"action\":{\"type\":\"string\"},\"visible\":{\"type\":\"boolean\"},\"changed\":{\"type\":\"boolean\"},\"msg\":{\"type\":\"string\"}}}",
    requiresPrivilege: false,
    operationModel: "single",
    operations: [],
    subOperations: [],
    primaryOperation: null,
  },
  {
    id: "android_setting",
    endpoint: "/setting",
    description: "Android 系统设置读写：settings get/put/list，namespace 为 global/system/secure。改设置影响系统行为，请谨慎。",
    parameters: {"action":{"type":"string","description":"get=读；put=写；list=列出某 namespace 全部","enum":["get","put","list"]},"namespace":{"type":"string","description":"设置命名空间","enum":["global","system","secure"]},"key":{"type":"string","description":"设置项 key"},"value":{"type":"string","description":"put 时写入的值"}},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['action']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"exit_code\":{\"type\":\"number\"},\"stdout\":{\"type\":\"string\"},\"stderr\":{\"type\":\"string\"},\"error\":{\"type\":\"string\"},\"namespace\":{\"type\":\"string\"},\"key\":{\"type\":\"string\"},\"value\":{\"type\":\"string\"},\"range\":{\"type\":\"string\"}}}",
    requiresPrivilege: true,
    operationModel: "single",
    operations: [],
    subOperations: [],
    primaryOperation: null,
  },
  {
    id: "android_screenshot",
    endpoint: "/screenshot",
    description: "截取当前屏幕，保存为 PNG，返回文件路径。默认存到 /sdcard/DeepSeekHarness/screenshots/。",
    parameters: {"save_path":{"type":"string","description":"可选，完整保存路径；留空自动生成"}},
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
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"exit_code\":{\"type\":\"number\"},\"stdout\":{\"type\":\"string\"},\"stderr\":{\"type\":\"string\"},\"error\":{\"type\":\"string\"},\"path\":{\"type\":\"string\"}}}",
    requiresPrivilege: true,
    operationModel: "single",
    operations: [],
    subOperations: [],
    primaryOperation: null,
  },
  {
    id: "android_input",
    endpoint: "/input",
    description: "模拟用户输入（需特权通道 root/Shizuku）：点击坐标、滑动、输入文本、发送按键事件。用于自动化操作当前屏幕。坐标以屏幕像素为单位。text 动作：纯 ASCII 走系统 input text；含中文/emoji 等非 ASCII 字符时自动改为「写剪贴板 + 粘贴」——input text 通道会静默丢弃非 ASCII 字符且不报错，绝不能用它输入中文。中文也可直接用无障碍版 android_type。",
    parameters: {"action":{"type":"string","description":"tap=点击；swipe=滑动；text=输入文本；keyevent=按键","enum":["tap","swipe","text","keyevent"]},"x":{"type":"number","description":"tap 的 x 坐标 / swipe 起点 x"},"y":{"type":"number","description":"tap 的 y 坐标 / swipe 起点 y"},"x2":{"type":"number","description":"swipe 终点 x"},"y2":{"type":"number","description":"swipe 终点 y"},"duration":{"type":"number","description":"swipe 持续时间(毫秒，默认 300)"},"text":{"type":"string","description":"text 动作要输入的文本（支持中文：非 ASCII 会自动走剪贴板粘贴）"},"keycode":{"type":"number","description":"keyevent 的按键码，如 3=HOME, 4=BACK, 26=POWER"}},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['action']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"exit_code\":{\"type\":\"number\"},\"stdout\":{\"type\":\"string\"},\"stderr\":{\"type\":\"string\"},\"error\":{\"type\":\"string\"},\"action\":{\"type\":\"string\"},\"injected\":{\"type\":\"boolean\"},\"x\":{\"type\":\"number\"},\"y\":{\"type\":\"number\"},\"screenW\":{\"type\":\"number\"},\"screenH\":{\"type\":\"number\"},\"targetPackage\":{\"type\":\"string\"}}}",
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
export const DEFERRED = {
  "android_package": "needs a privileged pm command route (install-create/write/commit, uninstall, clear) on the App side",
  "android_app": "needs a privileged am/dumpsys command route (start, force-stop, foreground query) on the App side"
};

/** The privilege predicate the reference gates its roster on: ROOT_AVAILABLE / SHIZUKU_AVAILABLE. */
export const PRIVILEGE = { env: ["ROOT_AVAILABLE", "SHIZUKU_AVAILABLE"] };
