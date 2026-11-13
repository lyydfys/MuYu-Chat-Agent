// GENERATED FILE - do not edit by hand.
// Sources:  schema-fixture.json (runtime reflection of @deepseek-ai/dsh-tool-browser)
//           src/parameters.json, src/descriptions.json, src/endpoints.json
// Generator: build.mjs
//
// Tool ids, parameters and output schemas are what the reference package's own apply() passed to defineTool.
// Deferred tools (present in the fixture, absent here): none.

export const TOOL_CONTRACT = [
  {
    id: "browser_caps",
    endpoint: "/browser",
    description: "查看 AI 浏览器的能力与限制（引擎类型、预算、ref 方案、已知降级）。第一次用浏览器前调一次。",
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
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"surface\":{\"type\":\"string\"},\"engine\":{\"type\":\"string\"},\"webviewUa\":{\"type\":\"string\"},\"maxNodes\":{\"type\":\"number\"},\"maxName\":{\"type\":\"number\"},\"maxText\":{\"type\":\"number\"},\"refScheme\":{\"type\":\"string\"},\"viewport\":{\"type\":\"object\",\"additionalProperties\":true},\"notes\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"reason\":{\"type\":\"string\"},\"error\":{\"type\":\"string\"}}}",
    requiresPrivilege: false,
    operationModel: "single",
    operations: ["caps"],
    subOperations: [],
    primaryOperation: "caps",
  },
  {
    id: "browser_open",
    endpoint: "/browser",
    description: "打开一个网页并等它加载完成（只允许 http/https；禁止本机回环地址）。打开后请用 browser_snapshot 看结构、或 browser_find 直接找元素 —— 不要靠截图猜。",
    parameters: {},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['url']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"url\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},\"pageGeneration\":{\"type\":\"number\"},\"loadState\":{\"type\":\"string\"},\"ready\":{\"type\":\"boolean\"},\"reason\":{\"type\":\"string\"},\"error\":{\"type\":\"string\"},\"hint\":{\"type\":\"string\"},\"tabId\":{\"type\":\"string\"}}}",
    requiresPrivilege: false,
    operationModel: "single",
    operations: ["open"],
    subOperations: [],
    primaryOperation: "open",
  },
  {
    id: "browser_tabs",
    endpoint: "/browser",
    description: "管理浏览器页签：list 列出现有页签 / new 开新页签 / switch 切换 / close 关闭。每个页签有**自己独立的一套 ref、快照与页面代次**；带 tabId 的动作必须落在当前激活页签上，否则会回 stale-tab（防止在 A 页签拿的 ref 点到 B 页签上）。",
    parameters: {},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['op']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"reason\":{\"type\":\"string\"},\"error\":{\"type\":\"string\"},\"hint\":{\"type\":\"string\"},\"count\":{\"type\":\"number\"},\"activeTabId\":{\"type\":\"string\"},\"tabId\":{\"type\":\"string\"},\"newTabId\":{\"type\":\"string\"},\"closed\":{\"type\":\"string\"},\"url\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},\"loadState\":{\"type\":\"string\"},\"pageGeneration\":{\"type\":\"number\"},\"hasSnapshot\":{\"type\":\"boolean\"},\"tabs\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"additionalProperties\":true}}}}",
    requiresPrivilege: false,
    operationModel: "expands",
    operations: ["tabs.list","tabs.new","tabs.switch","tabs.close"],
    subOperations: [],
    primaryOperation: null,
  },
  {
    id: "browser_snapshot",
    endpoint: "/browser",
    description: "读取页面结构（**结构化 DOM 快照**，不是截图）：返回语义元素节点表 ref/role/name/bounds/inView/disabled。首次调用返回全量；之后传 since=<上次的 pageGeneration> 只返回变化（added/removed/changed + 文字变化 newText），页面没变时极其省 token。需要看**提交后的回显/纯文本**时传 includeText=true（可见文本按行返回）。注意：pageGeneration 现在会随 DOM 变化递增（不只是导航），所以点击后 since 差分能真实反映变化。拿到 ref 后用 browser_click / browser_type 操作。",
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
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"full\":{\"type\":\"boolean\"},\"unchanged\":{\"type\":\"boolean\"},\"tabId\":{\"type\":\"string\"},\"url\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},\"pageGeneration\":{\"type\":\"number\"},\"nodeCount\":{\"type\":\"number\"},\"nodes\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"additionalProperties\":true}},\"added\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"additionalProperties\":true}},\"removed\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"changed\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"additionalProperties\":true}},\"unchangedCount\":{\"type\":\"number\"},\"truncated\":{\"type\":\"boolean\"},\"text\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"newText\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"textChanged\":{\"type\":\"boolean\"},\"viewport\":{\"type\":\"object\",\"additionalProperties\":true},\"refScheme\":{\"type\":\"string\"},\"reason\":{\"type\":\"string\"},\"error\":{\"type\":\"string\"},\"hint\":{\"type\":\"string\"}}}",
    requiresPrivilege: false,
    operationModel: "single",
    operations: ["snapshot"],
    subOperations: [],
    primaryOperation: "snapshot",
  },
  {
    id: "browser_find",
    endpoint: "/browser",
    description: "在当前页面里按**文本或角色**查找可交互元素，返回少量候选（含 ref）——大页面首选，比拉全量快照省得多。命中的元素会自动打 ref，因此 find 之后可以直接 browser_click。",
    parameters: {},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['query']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"query\":{\"type\":\"string\"},\"matched\":{\"type\":\"number\"},\"candidates\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"additionalProperties\":true}},\"pageGeneration\":{\"type\":\"number\"},\"url\":{\"type\":\"string\"},\"tabId\":{\"type\":\"string\"},\"reason\":{\"type\":\"string\"},\"error\":{\"type\":\"string\"},\"hint\":{\"type\":\"string\"}}}",
    requiresPrivilege: false,
    operationModel: "single",
    operations: ["find"],
    subOperations: [],
    primaryOperation: "find",
  },
  {
    id: "browser_click",
    endpoint: "/browser",
    description: "按 ref 点击页面元素（看得见时走真原生触摸；承载窗不可见时**退回 JS 点击兜底** —— 返回值里的 `via` 会说明走的哪条：touch / js / touch+js）。必须先用 browser_snapshot 或 browser_find 拿到 ref；ref 属于拿到它的那个页签：如果那个页签不是当前激活页签，会回 **stale-tab**（防点错页面）——先 browser_tabs{op:'switch',tabId} 切过去再点。返回里 changed=true 表示页面确实变了；**newText 直接给出点击后新出现的可见文本**（提交回显不用再 read）；fromGeneration/toGeneration 不等也证明页面变了。changed=false 表示没点动（别重复点，先重新快照）。",
    parameters: {},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['ref']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"ref\":{\"type\":\"string\"},\"changed\":{\"type\":\"boolean\"},\"via\":{\"type\":\"string\"},\"newText\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"fromGeneration\":{\"type\":\"number\"},\"toGeneration\":{\"type\":\"number\"},\"url\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},\"pageGeneration\":{\"type\":\"number\"},\"loadState\":{\"type\":\"string\"},\"clickedAt\":{\"type\":\"array\",\"items\":{\"type\":\"number\"}},\"delta\":{\"type\":\"object\",\"additionalProperties\":true},\"reason\":{\"type\":\"string\"},\"error\":{\"type\":\"string\"},\"hint\":{\"type\":\"string\"}}}",
    requiresPrivilege: false,
    operationModel: "single",
    operations: ["click"],
    subOperations: [],
    primaryOperation: "click",
  },
  {
    id: "browser_type",
    endpoint: "/browser",
    description: "往指定 ref 的输入框写文字（默认先清空再写；replace=false 则追加）。返回 via（execCommand / setter）与 dispatched（input/change 事件是否已派发）——写完后通常配合 browser_click 提交；提交是否成功看 click 的 newText，或 snapshot{includeText:true}。",
    parameters: {},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['ref', 'text']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"ref\":{\"type\":\"string\"},\"value\":{\"type\":\"string\"},\"via\":{\"type\":\"string\"},\"dispatched\":{\"type\":\"boolean\"},\"changed\":{\"type\":\"boolean\"},\"pageGeneration\":{\"type\":\"number\"},\"fromGeneration\":{\"type\":\"number\"},\"toGeneration\":{\"type\":\"number\"},\"reason\":{\"type\":\"string\"},\"error\":{\"type\":\"string\"},\"hint\":{\"type\":\"string\"}}}",
    requiresPrivilege: false,
    operationModel: "single",
    operations: ["type"],
    subOperations: [],
    primaryOperation: "type",
  },
  {
    id: "browser_read",
    endpoint: "/browser",
    description: "读取页面正文文本（不是 OCR：直接读 DOM 文本）。给定 ref 则只读该元素。如果 ref 是 input/textarea/select，返回结构化字段（tag/type/value/placeholder/disabled）——**输入框的内容在 value 里**，不是 textContent，读出来是空的别误判成被清空。超长会自动截断。",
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
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"ref\":{\"type\":\"string\"},\"text\":{\"type\":\"string\"},\"chars\":{\"type\":\"number\"},\"truncated\":{\"type\":\"boolean\"},\"field\":{\"type\":\"boolean\"},\"tag\":{\"type\":\"string\"},\"type\":{\"type\":\"string\"},\"value\":{\"type\":\"string\"},\"placeholder\":{\"type\":\"string\"},\"disabled\":{\"type\":\"boolean\"},\"reason\":{\"type\":\"string\"},\"error\":{\"type\":\"string\"},\"hint\":{\"type\":\"string\"}}}",
    requiresPrivilege: false,
    operationModel: "single",
    operations: ["read"],
    subOperations: [],
    primaryOperation: "read",
  },
  {
    id: "browser_nav",
    endpoint: "/browser",
    description: "浏览器的导航动作：back（后退）/ forward（前进）/ reload（重载）/ close（关掉浏览器释放内存）。",
    parameters: {},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['op']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"op\":{\"type\":\"string\"},\"url\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},\"pageGeneration\":{\"type\":\"number\"},\"loadState\":{\"type\":\"string\"},\"closed\":{\"type\":\"boolean\"},\"reason\":{\"type\":\"string\"},\"error\":{\"type\":\"string\"},\"hint\":{\"type\":\"string\"}}}",
    requiresPrivilege: false,
    operationModel: "subOp",
    operations: ["nav"],
    subOperations: ["back","forward","reload","close","down","up","top","bottom"],
    primaryOperation: "nav",
  },
  {
    id: "browser_scroll",
    endpoint: "/browser",
    description: "滚动页面（down/up/top/bottom）。滚动后如需操作新出现的元素，先 browser_snapshot{since} 或 browser_find。",
    parameters: {},
    rawParameterDocs: {
      "type": {"type":"string","description":"object"},
      "properties": {"type":"string","description":""},
      "required": {"type":"string","description":"['direction']"}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"scrollY\":{\"type\":\"number\"},\"innerHeight\":{\"type\":\"number\"},\"docHeight\":{\"type\":\"number\"},\"reason\":{\"type\":\"string\"},\"error\":{\"type\":\"string\"}}}",
    requiresPrivilege: false,
    operationModel: "single",
    operations: ["scroll"],
    subOperations: [],
    primaryOperation: "scroll",
  },
];

export const TOOL_IDS = TOOL_CONTRACT.map((t) => t.id);

/** Port the App's capability server listens on, measured from the reference package. */
export const TRANSPORT = {
  portEnv: "APP_NOTIFY_PORT",
  portDefault: 3081,
  envelope: "post",
};

/** Tool ids the reference declares but MCA does not register yet, each with the concrete reason. */
export const DEFERRED = {};

/** The privilege predicate the reference gates its roster on: ROOT_AVAILABLE / SHIZUKU_AVAILABLE. */
export const PRIVILEGE = { env: ["ROOT_AVAILABLE", "SHIZUKU_AVAILABLE"] };
