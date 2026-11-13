// GENERATED FILE - do not edit by hand.
// Sources:  schema-fixture.json        output schemas, verbatim from the reference
//           src/parameters.json        parameter maps and their model-facing descriptions
//           src/descriptions.json      tool descriptions, verbatim (the model's selection signal)
//           src/endpoints.json         tool id -> capability-bridge route
// Generator: build.mjs
//
// The model-facing contract lives here so test/contract.test.mjs can prove it identical to the measured fixtures.
// Changing this file by hand defeats that proof; change the fixtures and regenerate.

export const TOOL_CONTRACT = [
  {
    id: "android_a11y_status",
    endpoint: "/status",
    strategy: "inline",
    description: "查询 DeepSeek Harness 无障碍服务（屏幕助手）是否已开启，以及当前屏幕焦点应用。无障碍服务开启后，AI 才能读取屏幕内容并替你点击/输入/滚动（android_screen/android_tap 等）。返回结构化状态：running / 服务组件 / 前台应用 / 可读控件数 / 能力（读屏、手势注入、截图）/ Android API。若未开启（running=false），请引导用户：系统设置 → 无障碍 →（已下载的服务/服务）→ 开启「DeepSeek Harness 屏幕助手」。",
    parameters: {

    },
    // The schema is data in the fixture, but the runtime hands outputSchema to JSON.parse, so the package carries it as JSON
    // text. Serialising twice is what makes it a string in the emitted module: once to produce the JSON, once to quote it.
    // One level would embed an object literal, and JSON.parse would then receive "[object Object]".
    // Serialised twice so the emitted module carries JSON TEXT (the runtime parses it), and stripped of the required keyword,
    // which the host's value schema DSL rejects. Every declared field, its type and description stay.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"running\":{\"type\":\"boolean\"},\"package\":{\"type\":\"string\"},\"foregroundPackage\":{\"type\":\"string\"},\"serviceName\":{\"type\":\"string\"},\"nodeCount\":{\"type\":\"number\"},\"canScreenshot\":{\"type\":\"boolean\"},\"canReadScreen\":{\"type\":\"boolean\"},\"canGesture\":{\"type\":\"boolean\"},\"apiLevel\":{\"type\":\"number\"}}}",
  },
  {
    id: "android_screen",
    endpoint: "/dump",
    strategy: "inline",
    description: "读取当前屏幕的控件树（无障碍）：返回前台应用包名、屏幕可见控件的文字/描述/坐标/可点击性。坐标是屏幕绝对像素坐标，可直接用于 android_tap 的 x/y。用于回答「屏幕上现在有什么」「帮我找到某某按钮/选项」「当前在哪个界面」。需要已开启无障碍服务。",
    parameters: {

    },
    // The schema is data in the fixture, but the runtime hands outputSchema to JSON.parse, so the package carries it as JSON
    // text. Serialising twice is what makes it a string in the emitted module: once to produce the JSON, once to quote it.
    // One level would embed an object literal, and JSON.parse would then receive "[object Object]".
    // Serialised twice so the emitted module carries JSON TEXT (the runtime parses it), and stripped of the required keyword,
    // which the host's value schema DSL rejects. Every declared field, its type and description stay.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"package\":{\"type\":\"string\"},\"count\":{\"type\":\"number\"},\"truncated\":{\"type\":\"boolean\"},\"hint\":{\"type\":\"string\"},\"nodes\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"text\":{\"type\":\"string\"},\"desc\":{\"type\":\"string\"},\"cls\":{\"type\":\"string\"},\"x\":{\"type\":\"number\"},\"y\":{\"type\":\"number\"},\"w\":{\"type\":\"number\"},\"h\":{\"type\":\"number\"},\"clickable\":{\"type\":\"boolean\"},\"input\":{\"type\":\"boolean\"},\"checked\":{\"type\":\"boolean\"},\"selected\":{\"type\":\"boolean\"},\"scrollable\":{\"type\":\"boolean\"},\"depth\":{\"type\":\"number\"}}}}}}",
  },
  {
    id: "android_tap",
    endpoint: "/tap",
    strategy: "inline",
    description: "点击屏幕上的控件。传 text（控件文字，模糊包含匹配，优先可点击项）、desc（内容描述）、x/y（屏幕绝对像素坐标）或 fx/fy（0~1 分数坐标）。优先用 fx/fy 分数坐标（相对屏幕比例）：截图会被模型查看器缩放，用绝对像素容易点偏，分数坐标免疫缩放。至少给一个；同时给了 text 与坐标时按 text 查找优先，找不到再按坐标点。需要已开启无障碍服务。返回命中信息：matchedText / bounds / nodeIndex（即 android_screen 列表里的下标）/ clickableAncestor，以及点击后 pageChanged（页面是否真的变了）和 newTitle（新页面首条文字）；多命中时给 candidates 供改用坐标。",
    parameters: {
      "text": {"type":"string","description":"控件文字（模糊包含匹配）"},
      "desc": {"type":"string","description":"控件内容描述（模糊包含匹配）"},
      "x": {"type":"number","description":"屏幕绝对 x 坐标（像素）"},
      "y": {"type":"number","description":"屏幕绝对 y 坐标（像素）"},
      "fx": {"type":"number","description":"分数 x 坐标（0~1，相对屏幕宽度比例；推荐，避免截图缩放误差）"},
      "fy": {"type":"number","description":"分数 y 坐标（0~1，相对屏幕高度比例；推荐，避免截图缩放误差）"}
    },
    // The schema is data in the fixture, but the runtime hands outputSchema to JSON.parse, so the package carries it as JSON
    // text. Serialising twice is what makes it a string in the emitted module: once to produce the JSON, once to quote it.
    // One level would embed an object literal, and JSON.parse would then receive "[object Object]".
    // Serialised twice so the emitted module carries JSON TEXT (the runtime parses it), and stripped of the required keyword,
    // which the host's value schema DSL rejects. Every declared field, its type and description stay.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"found\":{\"type\":\"boolean\"},\"method\":{\"type\":\"string\"},\"matchedText\":{\"type\":\"string\"},\"matchedDesc\":{\"type\":\"string\"},\"bounds\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"x\":{\"type\":\"number\"},\"y\":{\"type\":\"number\"},\"w\":{\"type\":\"number\"},\"h\":{\"type\":\"number\"}}},\"nodeIndex\":{\"type\":\"number\"},\"clickableAncestor\":{\"type\":\"boolean\"},\"compared\":{\"type\":\"boolean\"},\"pageChanged\":{\"type\":\"boolean\"},\"newTitle\":{\"type\":\"string\"},\"candidates\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"text\":{\"type\":\"string\"},\"desc\":{\"type\":\"string\"},\"x\":{\"type\":\"number\"},\"y\":{\"type\":\"number\"},\"w\":{\"type\":\"number\"},\"h\":{\"type\":\"number\"},\"nodeIndex\":{\"type\":\"number\"},\"clickable\":{\"type\":\"boolean\"}}}}}}",
  },
  {
    id: "android_type",
    endpoint: "/input",
    strategy: "inline",
    description: "在当前聚焦的输入框中输入文本（通过无障碍服务）。输入前通常先用 android_tap 点击目标输入框使其聚焦。需要已开启无障碍服务。\n限制（真机实测）：网页/WebView、contenteditable（例如 DSH 自己的聊天输入框）对无障碍输入不可靠——setText 只改无障碍节点、不触发前端 input 事件；paste:true 也常只落到输入法候选栏、不提交。这类目标请改用系统级 android_input（先 tap 聚焦再 text 输入，两条路径均已实测可用）。\n另一个前提：无障碍点击不保证建立输入焦点（键盘没弹出就是没聚焦）——先用 android_input 的 tap 聚焦并确认键盘弹出，再输入。原生 App 的 EditText 用默认 setText 即可。\n注：本工具是无障碍版输入（不需要 root/Shizuku）；android_input 需要已授权 Shizuku/root，两者能力不同。",
    parameters: {
      "text": {"type":"string","description":"要输入的文本"},
      "paste": {"type":"boolean","description":"是否用剪贴板粘贴方式输入（WebView/网页输入框建议 true；默认 false 用 setText）"}
    },
    // The schema is data in the fixture, but the runtime hands outputSchema to JSON.parse, so the package carries it as JSON
    // text. Serialising twice is what makes it a string in the emitted module: once to produce the JSON, once to quote it.
    // One level would embed an object literal, and JSON.parse would then receive "[object Object]".
    // Serialised twice so the emitted module carries JSON TEXT (the runtime parses it), and stripped of the required keyword,
    // which the host's value schema DSL rejects. Every declared field, its type and description stay.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"focused\":{\"type\":\"boolean\"},\"method\":{\"type\":\"string\"}}}",
  },
  {
    id: "android_scroll",
    endpoint: "/scroll",
    strategy: "inline",
    description: "在当前可滚动区域滚动屏幕：direction 为 up（向上滚动看更上面内容）/ down / left / right。用于翻页、浏览长列表。需要已开启无障碍服务。返回 changed（前后读屏对比是否真的滚动了）和 atEdge（没滚动时是到 top/bottom/left/right 边界，不是注入失败），不必再补一次 android_screen 比对。",
    parameters: {
      "direction": {"type":"string","description":"滚动方向"}
    },
    // The schema is data in the fixture, but the runtime hands outputSchema to JSON.parse, so the package carries it as JSON
    // text. Serialising twice is what makes it a string in the emitted module: once to produce the JSON, once to quote it.
    // One level would embed an object literal, and JSON.parse would then receive "[object Object]".
    // Serialised twice so the emitted module carries JSON TEXT (the runtime parses it), and stripped of the required keyword,
    // which the host's value schema DSL rejects. Every declared field, its type and description stay.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"method\":{\"type\":\"string\"},\"direction\":{\"type\":\"string\"},\"changed\":{\"type\":\"boolean\"},\"compared\":{\"type\":\"boolean\"},\"atEdge\":{\"type\":\"string\"},\"nodeCountBefore\":{\"type\":\"number\"},\"nodeCountAfter\":{\"type\":\"number\"},\"firstTextBefore\":{\"type\":\"string\"},\"firstTextAfter\":{\"type\":\"string\"}}}",
  },
  {
    id: "android_swipe",
    endpoint: "/swipe",
    strategy: "shared:swipeOutput",
    description: "在屏幕上从起点滑动到终点（按下→移动→抬起，单指）。参数可用屏幕绝对像素（x1/y1→x2/y2）或分数坐标（fx1/fy1→fx2/fy2，0~1，推荐）。durationMs 控制滑动时长（默认 300ms；慢速拖动可加大到 800~1500ms）。适合翻页、划动列表、游戏内转向/拖动。需要已开启无障碍服务。返回 changed / atEdge：滑动后页面没变化时会指出已到哪一侧边界（上滑到底=bottom），不用再补读屏确认。",
    parameters: {
      "x1": {"type":"number","description":"起点 x（像素）"},
      "y1": {"type":"number","description":"起点 y（像素）"},
      "x2": {"type":"number","description":"终点 x（像素）"},
      "y2": {"type":"number","description":"终点 y（像素）"},
      "fx1": {"type":"number","description":"起点分数 x（0~1，推荐）"},
      "fy1": {"type":"number","description":"起点分数 y（0~1，推荐）"},
      "fx2": {"type":"number","description":"终点分数 x（0~1，推荐）"},
      "fy2": {"type":"number","description":"终点分数 y（0~1，推荐）"},
      "durationMs": {"type":"number","description":"滑动时长毫秒（默认 300）"},
      "finger": {"type":"number","description":"可选：指定手指（0~7）；若该手指正按住则从当前位置滑到终点并抬起"}
    },
    // The schema is data in the fixture, but the runtime hands outputSchema to JSON.parse, so the package carries it as JSON
    // text. Serialising twice is what makes it a string in the emitted module: once to produce the JSON, once to quote it.
    // One level would embed an object literal, and JSON.parse would then receive "[object Object]".
    // Serialised twice so the emitted module carries JSON TEXT (the runtime parses it), and stripped of the required keyword,
    // which the host's value schema DSL rejects. Every declared field, its type and description stay.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"durationMs\":{\"type\":\"number\"},\"held\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"finger\":{\"type\":\"number\"},\"x\":{\"type\":\"number\"},\"y\":{\"type\":\"number\"},\"fx\":{\"type\":\"number\"},\"fy\":{\"type\":\"number\"},\"elapsedMs\":{\"type\":\"number\"}}}},\"direction\":{\"type\":\"string\"},\"changed\":{\"type\":\"boolean\"},\"compared\":{\"type\":\"boolean\"},\"atEdge\":{\"type\":\"string\"},\"nodeCountBefore\":{\"type\":\"number\"},\"nodeCountAfter\":{\"type\":\"number\"},\"firstTextBefore\":{\"type\":\"string\"},\"firstTextAfter\":{\"type\":\"string\"}}}",
  },
  {
    id: "android_hold",
    endpoint: "/hold",
    strategy: "shared:touchOutput",
    description: "在指定位置按住（长按）durationMs 毫秒后自动抬起，也可用 finger 指定手指。**需要一直按住不放（延续到后续操作）时，不要用本工具，改用 android_touch action=down**（down 后手指保持按住，可跨调用延续）。适合长按图标、游戏蓄力、按住等待等。需要已开启无障碍服务。",
    parameters: {
      "x": {"type":"number","description":"按住 x（像素）"},
      "y": {"type":"number","description":"按住 y（像素）"},
      "fx": {"type":"number","description":"分数 x（0~1，推荐）"},
      "fy": {"type":"number","description":"分数 y（0~1，推荐）"},
      "durationMs": {"type":"number","description":"按住时长毫秒（默认 500）"},
      "finger": {"type":"number","description":"可选：指定手指（0~7）"}
    },
    // The schema is data in the fixture, but the runtime hands outputSchema to JSON.parse, so the package carries it as JSON
    // text. Serialising twice is what makes it a string in the emitted module: once to produce the JSON, once to quote it.
    // One level would embed an object literal, and JSON.parse would then receive "[object Object]".
    // Serialised twice so the emitted module carries JSON TEXT (the runtime parses it), and stripped of the required keyword,
    // which the host's value schema DSL rejects. Every declared field, its type and description stay.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"durationMs\":{\"type\":\"number\"},\"held\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"finger\":{\"type\":\"number\"},\"x\":{\"type\":\"number\"},\"y\":{\"type\":\"number\"},\"fx\":{\"type\":\"number\"},\"fy\":{\"type\":\"number\"},\"elapsedMs\":{\"type\":\"number\"}}}}}}",
  },
  {
    id: "android_touch",
    endpoint: "/touch",
    strategy: "shared:touchOutput",
    description: "虚拟触摸屏状态式控制：action=down（按下并保持）/ move（按住的手指滑到新位置）/ up（抬起）。每根手指用 finger 编号（0~7）区分，多根手指可同时按住——多指操作的基础。**典型用法：按住摇杆 = down(0) 在摇杆位置，然后 move(0) 拖动控制方向，松开 = up(0)**。down 之后手指一直按住，直到你 up / android_touch_status 确认 / 超时（30s）自动抬起。跨调用延续：down(0) 后可直接调 android_tap/android_gesture 等，按住的手指不会被松开（自动并入后续手势）。坐标支持 x/y 或 fx/fy（0~1，推荐）。需要已开启无障碍服务。",
    parameters: {
      "action": {"type":"string","description":"down=按下保持 / move=按住移动 / up=抬起"},
      "finger": {"type":"number","description":"手指编号 0~7（多指的关键：每根手指一个编号）"},
      "x": {"type":"number","description":"目标 x（像素）"},
      "y": {"type":"number","description":"目标 y（像素）"},
      "fx": {"type":"number","description":"分数 x（0~1，推荐）"},
      "fy": {"type":"number","description":"分数 y（0~1，推荐）"}
    },
    // The schema is data in the fixture, but the runtime hands outputSchema to JSON.parse, so the package carries it as JSON
    // text. Serialising twice is what makes it a string in the emitted module: once to produce the JSON, once to quote it.
    // One level would embed an object literal, and JSON.parse would then receive "[object Object]".
    // Serialised twice so the emitted module carries JSON TEXT (the runtime parses it), and stripped of the required keyword,
    // which the host's value schema DSL rejects. Every declared field, its type and description stay.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"durationMs\":{\"type\":\"number\"},\"held\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"finger\":{\"type\":\"number\"},\"x\":{\"type\":\"number\"},\"y\":{\"type\":\"number\"},\"fx\":{\"type\":\"number\"},\"fy\":{\"type\":\"number\"},\"elapsedMs\":{\"type\":\"number\"}}}}}}",
  },
  {
    id: "android_gesture",
    endpoint: "/gesture",
    strategy: "shared:touchOutput",
    description: "一次执行一组多指手势（底层多笔时间轴，全部同时注入，真多指）。strokes 数组按顺序在时间轴上执行，支持：\n- down: 按下并保持 {kind:'down', finger, x/y 或 fx/fy}\n- move: 按住的手指滑到新位置 {kind:'move', finger, x/y 或 fx/fy}\n- up: 抬起 {kind:'up', finger}\n- tap: 点按 {kind:'tap', x/y 或 fx/fy, [finger], [durationMs]}\n- swipe: 滑动 {kind:'swipe', x/y 或 fx/fy → x2/y2 或 fx2/fy2, [durationMs]}\n- hold: 按下→保持 durationMs→抬起 {kind:'hold', x/y 或 fx/fy, [durationMs], [finger]}\n- wait: 等待 {kind:'wait', ms}\n**典型游戏场景：左手按住摇杆同时右手点击 = [down(0, 摇杆), tap(1, 按钮)]**；按住摇杆拖动 = [down(0, 摇杆中心), move(0, 目标方向)]。down 的手指在请求结束后继续保持（可跨请求延续），直到 up / 超时自动抬起。坐标全部支持 fx/fy（0~1，推荐）。需要已开启无障碍服务。",
    parameters: {
      "strokes": {"type":"array","description":"笔类型"}
    },
    // The schema is data in the fixture, but the runtime hands outputSchema to JSON.parse, so the package carries it as JSON
    // text. Serialising twice is what makes it a string in the emitted module: once to produce the JSON, once to quote it.
    // One level would embed an object literal, and JSON.parse would then receive "[object Object]".
    // Serialised twice so the emitted module carries JSON TEXT (the runtime parses it), and stripped of the required keyword,
    // which the host's value schema DSL rejects. Every declared field, its type and description stay.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"durationMs\":{\"type\":\"number\"},\"held\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"finger\":{\"type\":\"number\"},\"x\":{\"type\":\"number\"},\"y\":{\"type\":\"number\"},\"fx\":{\"type\":\"number\"},\"fy\":{\"type\":\"number\"},\"elapsedMs\":{\"type\":\"number\"}}}}}}",
  },
  {
    id: "android_touch_status",
    endpoint: "/touch-status",
    strategy: "inline",
    description: "查询当前按住的手指（虚拟触摸屏状态）。用于确认之前 down 的手指是否还在按住、坐标在哪、按住多久。手指按住超过 30 秒会被自动抬起（安全机制）。需要已开启无障碍服务。",
    parameters: {

    },
    // The schema is data in the fixture, but the runtime hands outputSchema to JSON.parse, so the package carries it as JSON
    // text. Serialising twice is what makes it a string in the emitted module: once to produce the JSON, once to quote it.
    // One level would embed an object literal, and JSON.parse would then receive "[object Object]".
    // Serialised twice so the emitted module carries JSON TEXT (the runtime parses it), and stripped of the required keyword,
    // which the host's value schema DSL rejects. Every declared field, its type and description stay.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"},\"screenW\":{\"type\":\"number\"},\"screenH\":{\"type\":\"number\"},\"maxFingers\":{\"type\":\"number\"},\"holdTimeoutMs\":{\"type\":\"number\"},\"held\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"finger\":{\"type\":\"number\"},\"x\":{\"type\":\"number\"},\"y\":{\"type\":\"number\"},\"fx\":{\"type\":\"number\"},\"fy\":{\"type\":\"number\"},\"elapsedMs\":{\"type\":\"number\"}}}}}}",
  },
  {
    id: "android_back",
    endpoint: "/back",
    strategy: "factory-schema (read verbatim in the debug dump of the unnamed registration)",
    description: "模拟按下系统返回键（回到上一界面）。需要已开启无障碍服务。",
    parameters: {

    },
    // The schema is data in the fixture, but the runtime hands outputSchema to JSON.parse, so the package carries it as JSON
    // text. Serialising twice is what makes it a string in the emitted module: once to produce the JSON, once to quote it.
    // One level would embed an object literal, and JSON.parse would then receive "[object Object]".
    // Serialised twice so the emitted module carries JSON TEXT (the runtime parses it), and stripped of the required keyword,
    // which the host's value schema DSL rejects. Every declared field, its type and description stay.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"}}}",
  },
  {
    id: "android_home",
    endpoint: "/home",
    strategy: "factory-schema (read verbatim in the debug dump of the unnamed registration)",
    description: "模拟按下系统 Home 键（回到桌面）。需要已开启无障碍服务。",
    parameters: {

    },
    // The schema is data in the fixture, but the runtime hands outputSchema to JSON.parse, so the package carries it as JSON
    // text. Serialising twice is what makes it a string in the emitted module: once to produce the JSON, once to quote it.
    // One level would embed an object literal, and JSON.parse would then receive "[object Object]".
    // Serialised twice so the emitted module carries JSON TEXT (the runtime parses it), and stripped of the required keyword,
    // which the host's value schema DSL rejects. Every declared field, its type and description stay.
    outputSchema: "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"ok\":{\"type\":\"boolean\"},\"error\":{\"type\":\"string\"}}}",
  },
];

/** Tool ids in contract order. */
export const TOOL_IDS = TOOL_CONTRACT.map((t) => t.id);
