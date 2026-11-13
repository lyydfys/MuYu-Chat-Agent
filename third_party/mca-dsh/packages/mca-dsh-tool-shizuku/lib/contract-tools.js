// GENERATED FILE - do not edit by hand.
// Sources:  schema-fixture.json (runtime reflection of @deepseek-ai/dsh-tool-shizuku)
//           src/parameters.json, src/descriptions.json, src/endpoints.json
// Generator: build.mjs
//
// Tool ids, parameters and output schemas are what the reference package's own apply() passed to defineTool.
// Deferred tools (present in the fixture, absent here): none.

export const TOOL_CONTRACT = [
  {
    id: "shizuku_shell",
    endpoint: "/shell",
    description: "通过特权通道（root su 或 Shizuku，二选一，自动选择可用者）以系统 shell 权限执行一条命令，用于普通 bash 工具做不到的、需要系统/root 级权限的操作（例如 pm install/uninstall、am 启动/停止应用、settings 修改系统设置、dumpsys 查询系统状态、grant/revoke 运行时权限等）。命令会在已授权的通道下自动执行（默认无需逐次确认）；仅当环境变量 SHIZUKU_APPROVE=ask 时才需要逐次审批。优先用普通 `bash` 工具，只有确实需要系统特权时才用本工具。",
    parameters: {"command":{"type":"string","description":"要执行的 shell 命令。会以系统/root 权限运行，请写清楚、可审计。"},"timeout_ms":{"type":"number","description":"超时毫秒，默认 30000，最大 120000。"}},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['command']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"exit_code\":{\"type\":\"number\"},\"stdout\":{\"type\":\"string\"},\"stderr\":{\"type\":\"string\"},\"error\":{\"type\":\"string\"}}}",
    requiresPrivilege: true,
    operationModel: "single",
    operations: [],
    subOperations: [],
    primaryOperation: null,
  },
  {
    id: "shizuku_status",
    endpoint: "/status",
    description: "检查特权通道（root/Shizuku）是否可用且已授权。返回是否可用，以及失败时的原因。未授权时文件读写请使用 fs/bash 工具（只需所有文件访问权限），无需特权。",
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
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"available\":{\"type\":\"boolean\"},\"channel\":{\"type\":\"string\"},\"detail\":{\"type\":\"string\"}}}",
    requiresPrivilege: false,
    operationModel: "single",
    operations: [],
    subOperations: [],
    primaryOperation: null,
  },
  {
    id: "android_notify",
    endpoint: "/notify",
    description: "向用户手机发送一条系统通知（标题 + 正文）。**只需要通知权限（POST_NOTIFICATIONS），不需要 Shizuku/root**。用于：后台任务完成、需要用户关注、长时间任务的进度提醒等。如果返回 ok:false 且提示通知权限未授予，请让用户在系统设置里为本应用开启通知权限后重试。",
    parameters: {"title":{"type":"string","description":"通知标题，简短（建议不超过 20 字）。"},"text":{"type":"string","description":"通知正文，说明发生了什么或需要用户做什么。"}},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['title', 'text']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"posted\":{\"type\":\"boolean\"},\"visible\":{\"type\":\"boolean\"},\"evidence\":{\"type\":\"string\"}}}",
    requiresPrivilege: false,
    operationModel: "single",
    operations: [],
    subOperations: [],
    primaryOperation: null,
  },
  {
    id: "android_setting_app",
    endpoint: "/setting",
    description: "读写 App 自身的 Settings.System 设置。**写入不需要 Shizuku/root**（只需「修改系统设置」WRITE_SETTINGS 权限）；读取走特权 shell 的 settings get（需要 Shizuku/root 任一）。常用 key：screen_brightness（亮度 0-255）、screen_brightness_mode（0=手动 1=自动）、screen_off_timeout（屏幕超时毫秒，如 60000）、accelerometer_rotation（自动旋转 0/1）、font_scale（字体大小，如 1.0/1.3）、volume_music/volume_ring/volume_alarm/volume_notification（音量 0-15）、sound_effects_enabled（触摸音 0/1）、haptic_feedback_enabled（震动反馈 0/1）、notification_light_pulse（通知灯 0/1）、ringtone（铃声 Uri）。put 会带回 oldValue/newValue（一次调用就能确认翻转与还原）；改 Global/Secure 命名空间请用 shizuku_shell 的 settings 命令。",
    parameters: {"action":{"type":"string","description":"get=读当前值（走特权 shell）；put=写入（缺省，走 App WRITE_SETTINGS）","enum":["get","put"]},"key":{"type":"string","description":"Settings.System 的 key（见工具描述常用清单）"},"value":{"type":"string","description":"put 时要写入的值（数字或字符串）；action=get 时可省略"}},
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
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"namespace\":{\"type\":\"string\"},\"key\":{\"type\":\"string\"},\"value\":{\"type\":\"string\"},\"oldValue\":{\"type\":\"string\"},\"newValue\":{\"type\":\"string\"},\"stream\":{\"type\":\"string\"},\"level\":{\"type\":\"number\"},\"max\":{\"type\":\"number\"}}}",
    requiresPrivilege: false,
    operationModel: "single",
    operations: [],
    subOperations: [],
    primaryOperation: null,
  },
  {
    id: "android_clipboard",
    endpoint: "/clipboard",
    description: "读写手机剪贴板。**不需要 Shizuku/root 和任何特殊权限**。action=read 读取当前剪贴板内容；action=write 把 content 写入剪贴板（如 AI 生成代码/文本后让用户粘贴）。",
    parameters: {"action":{"type":"string","description":"read=读取剪贴板内容；write=写入剪贴板（需带 content）","enum":["read","write"]},"content":{"type":"string","description":"write 时要写入的文本内容"}},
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
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"content\":{\"type\":\"string\"},\"error\":{\"type\":\"string\"}}}",
    requiresPrivilege: false,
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
