# COGNARA 更新日志

COGNARA 的 Android 版本变更记录。

格式照 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)。每个版本对应一个 git tag，Release 与 APK 在 [Releases](https://github.com/0Sakura721/MAICM/releases) 页。

所有版本的 APK 均为 **arm64-v8a**（约 266 MB），签名 SHA-256 一致，可覆盖安装：

```
39:C5:69:D0:9E:7B:38:3A:51:E8:DF:67:26:CD:BB:31:D9:33:7F:41:CA:BC:B4:BC:6E:18:2C:06:8C:3A:65:E6
```

---

## [v1.6.3-m9] — 2027-01-01

- **设置弹窗半屏真修复**：全屏 sheet 的 `translate: none` 被 CSS 压缩器与同规则的 `transform: none` 合并吞掉，居中位移 -50% 一直生效，弹窗整体左上偏移半屏。改为 `translate: 0 0 !important` 并移除同规则 transform，设置弹窗类名再加移动端 top/left/translate 归零兜底。

## [v1.6.3-m8] — 2027-01-01

- **全面修 bug**：安卓壳（API 24–28 启动必崩、Node 重复启动、JNI 回调竞态、麦克风/相机权限、下载与外链 scheme、备份恢复竞态与 zip 上限、更新检查版本比较、WebView 生命周期与渲染进程崩溃恢复、端口占用校验）；移动端布局（Dialog/AlertDialog 高度上限与滚动、Popover/Dropdown/Select/toast 视口上限、AgentBar 展开层被裁）；网页端（删除死掉的 storage upload 路由、同源新标签改同窗口、auth-change 事件发射、9 个语言补排队文案）；品牌残留（分享图文件名、skill 文案、slogan 全语言统一、主色紫改 COGNARA 蓝）。

## [v1.6.3-m7] — 2027-01-01

- **修复设置弹窗在手机上只显示左半屏**：一条无条件 CSS 规则给弹窗加了 `translate: -50% -50%`，与全屏布局冲突，弹窗被推到屏幕外一半。改为仅桌面宽度生效，移动端全屏规则明确取消平移。

## [v1.6.3-m6] — 2027-01-01

- **网页内品牌图换成 COGNARA**：logo 横图、品牌标记、分享图、favicon/apple-icon 全部换成 COGNARA 图标与字标；slogan 改为 Cognitive Orchestrated Guidance, Navigation & Adaptive Reasoning Agent；主题色改深蓝。

## [v1.6.3-m5] — 2026-12-31

- **改名 COGNARA**：软件名、包名（`com.cognara.app`，新 App，旧数据不自动迁移）、图标、网页品牌、文档全部改为 COGNARA。仓库仍是 `0Sakura721/MAICM`，Release 与更新检查仍指向它；`@openmaic/*`、`OPENMAIC_*` 等上游内部标识保留。
- **去掉原生页面，WebView 为主**：删除原生首页/课程页/播放器控制条/原生设置页及 Compose+Miuix 外壳，启动后直接全屏网页版。保留启动进度页、数据备份/恢复、应用设置对话框（局域网开关/更新检查/更新通道）、前台服务保活。

## [v1.6.3-m4] — 2026-12-13

思考强度（reasoning effort）现在能在手机原生设置里调，不用再跳「网页版」。顺带修了大退后重连时重复启动运行时的问题。

### 新增

- **原生设置里的「课程模型」一栏**。设置面板顶部新增一节：显示当前课程模型的名字与 `provider:model`，并给出这个模型支持的思考档位。DeepSeek 是 `关闭 / 高 / 最大`，Gemini 是 `最少 / 低 / 中 / 高`，MiniMax 这类是 `关闭 / 开启`，Qwen、SiliconFlow 这类还会多一个 token 预算步进器。
  - 档位列表来自服务端 `GET /api/model-config` 返回的 `capabilities.thinking`，不是客户端写死的表。哪个厂商支持哪些档位由模型目录决定，新增模型不需要改客户端。
  - 写入走 `PUT /api/model-config`（`{kind:'slots'}`），与网页版「课程模型配置」的改动完全同一份数据。改动会保留 assignment 里的其它字段（备用模型、agent 传输方式），只替换 `thinking`——网页版的 `thinkingChange` 也是这么合并的。
  - **写在 WebView 里执行**。owner cookie 是 HttpOnly，从 Java 侧直接发请求会是一个"什么都不拥有"的新匿名身份，写进去等于没写。所以读取和写入都由页面里的 `fetch` 发起，结果通过已有的 `openmaicNative` 桥回传。
- **模型没配好时给出下一步**。没设课程模型 → 提示去网页版选一次；模型不支持思考 → 明确说"这个模型没有可调的思考强度"；管理员锁定了这个环节 → 说明被固定。空着一行不显示会看起来像界面坏了。

### 修复

- **大退后回来，运行时被重复启动**。`MainActivity.onCreate` 里判断 `savedInstanceState == null && bootStarted.compareAndSet(...)`，而 `bootStarted` 是**实例字段**——进程还活着、Activity 被系统重建（旋转、内存回收）时会尝试第二次 `node::Start`，每个进程只能跑一次，必然失败；`START_STICKY` 重启服务后也没人把运行时拉起来。
  - 现在先探测端口：已在监听就调 `adoptRunningServer()` 接管（收启动页、`loadUrl`、请求课程列表、拉起前台服务），不重启运行时。正在跑的那一步不会被作废。
  - `portAcceptsConnections()` 挪到后台线程（500ms 超时不能卡主线程），并修掉里面被压平成 `return true` 的分支。

### 验证

- `ModelThinkingTest`（14 个用例）：解析服务端视图、保留 assignment 其它字段、档位映射成 `openmaic.yml` 认的 `thinking` 结构、预算越界不外发、连点两次只写一次。
- `SettingsThinkingRowTest`（4 个 Robolectric 用例）：行能画出来、点「最大」写出 `{"effort":"max"}`、没配模型时显示提示而不留空、读取失败时保留屏幕其余部分。
- `tools/check-thinking-body.mjs`：把 Kotlin 生成的那几种 body 交给服务端真实的 `checkModelConfigShape` 校验，并确认 `agent` 环节拒绝 effort、`llm` 环节接受——这正是这一行只写 `llm` 的原因。
- `mobile/scripts/verify-runtime.mjs` 增加 `/api/model-config` 的运行时检查：`llm` slot 存在、带 `locked`/`effective`、指向的模型在 providers 里能找到。这一条在 CI 的真实 payload 上跑，不是替身。

### 已知限制

- 带工具调用的对话（工作台）只发「开启思考」，档位不生效——这是 `lib/ai/providers.ts` 的 deepseek 适配器行为，不是这次改动引入的。课程生成（大纲、内容）不带工具，档位生效。
- `agent` 环节在 `lib/config/model-slots.ts` 里标了 `noThinkingEffort`，因为它要工具调用，所以那一环节不提供档位。

---

## [v1.6.3-m3] — 2026-12-12

修复设置面板在手机上只占四分之三宽、右侧露出页面的问题。上一版（m2）试过一次但没生效，这次改了根因。

### 修复

- **设置面板不是全屏**。让面板全屏的规则原本写在 `app/home-mobile.css` 里，而那个文件只被 `app/classic-home.tsx` 导入；`SettingsDialog` 是由 `WorkspaceShell.tsx` 渲染的，那个路由加载的是 `workspace-shell.css`。所以进入工作台后这些规则根本不存在，面板退回 `DialogContent` 的 `max-w-3/4`。
  - 实测确认：去掉新规则的同样结构，在 411px 宽度下渲染为 **308px、left 206**——正好 75%、居中。深色模式下它左侧的遮罩和面板同色，边界看不出来，所以看起来像"从最左边开始的一条窄栏"。
  - 规则移到 `app/globals.css`（根布局在每个路由都加载它），不再取决于某个页面恰好引入了哪份样式表。
  - 断点用 **1023px** 而不是文件里其它地方用的 767：`setUseWideViewPort(false)` 曾让 WebView 以约 980 CSS 像素布局，767 会正好漏掉这种情况。
- **取消居中不能写 `translate: none`**。`-translate-x-1/2` 编译成 `translate: var(--tw-translate-x) var(--tw-translate-y)`，而压缩器会把 `transform: none` 和 `translate: none` 合并成 `transform: translate(0)`，**丢掉 `translate` 重置**。用打包后的样式表实测，面板落在 **(-198, -450)**——比原来的问题更糟。改为覆盖那两个变量（`--tw-translate-x/y: 0`），实测压缩后完整保留。
  - 同样的问题在 `home-mobile.css` 的两处设置面板样式里也存在，一并改成变量写法。抽屉那条单独的 `translate: none` 不受影响（实测：没有 `transform` 相邻时会原样保留）。

### 验证

- 用 Edge 在 **411×900** 和 **980×900** 两种视口下，加载**打包后的真实样式表**和面板真实的 class 列表测量：均位于 `(0,0)`、铺满、`translate=0px`、导航横排、拖拽柄 `display:none`。
- 反向对照：去掉规则时渲染为 75% 居中，确认该检查能失败。
- 上一版的检查用是手写的工具类替身，所以给出了假通过——这是这次改用真实编译产物的原因。

---

## [v1.6.3-m2] — 2026-12-12

修一个上一版带出来的问题：账号菜单里的「文档」点了是白屏 404。

### 修复

- **「文档」入口点了是 404 白屏**。这个链接拼的是本机的 `/docs/zh-cn/getting-started`，但打包手机版时 `packages/docs`（独立的 Next 文档站）被刻意排除了——它会让 APK 再大几十 MB。也就是说链接对网页部署是正确的，在手机上必然打不开。已从菜单移除，而不是改指向：下面一行就是「在 GitHub 上查看」，两个链接指向同一个地方比一个更糟。
  - `lib/docs-link.ts` 保留，并在文件头注明当前无人调用。它是带测试的纯函数，不会像不可达的界面那样误导人；将来若真要把文档站挂进来（桌面版，或手机版决定接受体积），需要的正是这张语言映射表。

---

## [v1.6.3-m1] — 2026-12-12

这一版把网页版的外壳换成了原生界面：启动就落在原生首页，输入主题直接在原生里开始生成。顺带修了几处让 App 看起来像"贴了层网页"的问题。

### 新增

- **原生首页**。渐变背景、立方体标识、"今天想学什么"、输入框，全部由 Compose 绘制，不再是 WebView 里的网页。下方仍是内置导览课和你的课程列表。
- **在原生首页直接生成课程**。输入主题点发送，App 在本地服务里创建会话并跳到工作台，生成过程和产出场景都在那里出现。此前必须先切到网页版才能开始。
- **个人 / 班级切换**。输入框下方两段式开关，决定这门课是按一个人自学、还是按老师带着全班上课来生成。默认"个人"，此时不改变任何发送内容——默认值不该写进每一门课的标题里。网页版的输入框也有同一个开关。
- **原生设置页从首页可达**。左上角齿轮直接打开，此前只能从课程库进入。

### 修复

- **启动后看不见原生首页**。`onPageFinished` 里有一句 `showWeb()`，网页一加载完就盖上来，等于做了原生首页也白做。改成显示原生外壳。
- **网页的响应式断点全部失效**。`setUseWideViewPort(false)` 会让 WebView 忽略页面的 `<meta name="viewport">`，用自己的默认宽度（约 980px）布局。结果是设置页选中桌面布局，只占屏幕四分之三，右侧露出模糊的首页。改成 `true` 后遵从 `width=device-width`，整个网页的断点才回到手机上该在的位置。
- **齿轮图标画的不是齿轮**。原来用交替半径画圆，得到的是四角星——宽身体、四个尖刺，像太阳或花，没人会去那里找设置。改成真实的梯形齿（8 齿，齿顶 12.6°、齿根 23.4°、齿间 21.6°）。另外加了闲置自动变淡：静止 34%，按下 100%，松手 2.6 秒后淡回，从原生切到网页时自动点亮。原来的 82% 一直叠在正文上，才是它一直没人注意到的原因。
- **导览课语音念的是旧品牌名**。文字 12 月改成了 COGNARA，但 15 条旁白音频是 11 月生成的，其中中英文各一条含品牌名。已重新生成，并用语音识别往返验证：转写结果为"在COGNARA里"和"With COGNARA"。
- **设置页在手机上不是全屏**。全屏样式原本挂在 `data-mobile` 上，而那个标志来自 `matchMedia`，在 Android WebView 高密度屏上并不可靠。改成直接用媒体查询，并让面板自己画背景。
- **应用内 GitHub 入口指向别人的仓库**。账户菜单和首页链接现在都指向本仓库。0 星时不再显示"★ 0"。

### 变更

- **移除 179 行死代码**：`IntroScreen.kt` 启动引导界面在导航里被移除后，界面本身留了下来，零调用点；`CognaraMark` 现在由首页使用，已随之恢复。
- **内置导览课的语音条目**共 15 条，只有两条含品牌名，其余未重做。

### 验证

- **81 个 JVM 测试**，其中 9 个在 Robolectric 下渲染真实界面并点击。
- `APK` workflow 额外验证：打包后的运行时能启动并创建课程、`/workspace` 路由可访问（工作台开关生效）。
- 网页侧新增 `course-audience.test.ts`（7 个）与 12 种语言的文案。

---

## [v1.6.2-m1] — 2026-12-06

手机版追上它运行的那个网页应用。这一版全部是 App 本身的工作：深色主题下也清楚的图标、原生绘制的幻灯片与测验（含自己的判分）、本机算出的学习报告，以及命名清理——只剩协议标识符还带旧名。

### 新增

- **测验原生绘制**。封面、作答、报告三阶段，支持单选、多选、简答。选择题本地判分，规则和网页版完全一致：所选集必须与答案集**恰好相等**，多勾一个是错的，不是"包含正确答案就算对"。简答题要模型，没配模型时标为**未自动批改**——不计分，分母只算真正判过的题。全卷简答时显示"全部待批改"，而不是算术上正确但没用的 "0 / 0"。
- **每门课的学习报告**。进度环、看过多少场景、测验得分、逐页明细，全部本机计算，不联网不调模型。报告里明写这些数字**不代表什么**：走完全部幻灯片是出勤，不是掌握。
- **原生设置页**，取代了 Java `AlertDialog` 的复选框和单选按钮。开关一样、"局域网开关下次启动生效"的说明一样，只是画得和 App 其他部分一致了。
- **图表、表格、公式、视频四种幻灯片元素**。图表按数据算坐标（柱/条、折线/面积、饼/环）；表格支持列宽比例、合并单元格和单元格样式；公式把能读懂的展开（`^2`→`²`、`\frac{a}{b}`→`(a)/(b)`）；视频画封面和播放角标。这四种原来是"暂不支持"占位块。
- **原生底栏的播放/暂停键**。`?embed=1` 用 CSS 隐藏了网页控制条，播放键就在里面，导致从原生播放器开始的幻灯片无法暂停。
- **64 个 JVM 测试**，覆盖解析器、判分规则、报告算术、版面落点和图标几何。`APK` 在 `assembleRelease` 之后跑 `testDebugUnitTest`，测试红了也仍留下 APK 可查。

### 修复

- **图标在任何背景下都清楚**。原来只有白色描边、内部透明：浅色启动器上像一圈淡环，圆角遮罩会削掉顶点，描边还超出 33 单位安全圆 0.22。现在加了半透明填充自带对比，描边收到 5.9（全部落在安全圆内），API 24–25 的回退图标也从"深灰底两个白方块"改成同款立方体配品牌紫。
- **主题图标（Android 13+）有了真正的剪影**。主题图标按 alpha 染色，所以这一层必须是纯形状。上一版用深色描边画在填充上想"挖出"内棱——不透明描边会**加入**剪影，染色结果是实心六边形。现在是 `fillType="evenOdd"` 加三个孔，坐标是算出来的不是目测的。
- **`fitScale` 对没有尺寸的文档返回 0** 而不是 `Infinity`。`coerceAtLeast` 拦不住无穷大，零尺寸画布会把每个元素画到无限偏移。解析器会归一化这两个字段，但这个函数除的是自己的输入，不该依赖调用方的承诺。
- **原生播放器翻页会记录访问**。原来只有 `openScene` 的原生分支记，导致 interactive 和 PBL 场景永远显示未看过，哪怕整门课都看完了。
- **"清除记录"能清掉访问记录**。它按 `visited:<id>:`（多一个冒号）匹配，访问集清不掉而测验键能清——所以看起来"清了一半"。
- **报告页有独立的返回层**。它画在课程页之上，`isInCourse()` 在下面仍为 true，返回键会关掉整门课而不是报告。这个标志还会泄漏到下一门课。
- **打开课程时就计算进度**，不再只等第一个场景打开之后——而那恰好是演示时的第一次访问。
- **清除记录会先问一次**，并告知结果。原来是一行红字，第一次点击就抹掉全部，没有撤销也没有确认。
- **内置导览课不再以旧产品名开场**。课程文档里有五处带着它，包括第一个场景的标题。

### 变更

- **所有用户可见的名字都叫 COGNARA**：启动提示、常驻通知的标题与渠道、logcat 提示（以及它提到的 logcat tag）、APK 文件名、导览课、所有文档。标识符保留：`com.cognara.app`、`@openmaic/*`、`OPENMAIC_*`、`openmaic.yml`、`X-OpenMAIC-*` 请求头都被两侧代码读取，改名会破坏升级、依赖解析和协议，而不是改变用户读到的东西。
- **移除两个工作流**：`sync-upstream.yml`（定时合并另一个仓库，本身已禁用）和 `publish-openmaic-skill.yml`。

---

## [v1.0.0-m24] — 2026-11-20

### 课堂界面重做

- **首页即工作台**。原来的首页和 Pro 工作台合并成一个界面：课程列表、对话、教室在同一屏。（#2094）
- **边缘拖拽折叠**。左侧栏和教室停靠区现在拖边缘就能收窄或展开，手机上可以用更小的宽度腾出教室空间。（#2239）
- **PBL 项目式学习改进**：里程碑之间保留对话历史（#2229）、项目导向和下一步可见性（#2230）、隔离评测超出沙箱预算时的处理（#2228）、冷启动等待独立预览（#2227）。
- **白板**：Child 尾巴不再重复代码文本（#2237）；Native 画板预览按渲染服务健康度门控（#2232）。
- 一批小修：首跑引导时序（#2253/#2251）、长草稿不被工具栏压住（#2252）、文件夹置顶保持（#2250）、字体选择器渲染（#2244/#2247）等。

### 手机端适配：交互页面缩放改为按槽位缩小视口

m21 里给缩放加了 0.7 的固定下限。这次换成更好的做法：**按槽位缩小逻辑视口本身**（内容超出时允许页面重排，缩放下限为拟合值的 0.75）。文字保持编写时的尺寸，而不是整幅 1280 画布被缩到看不清。

固定下限已删除；m21 保留下来的**键盘遮挡修复**（visual viewport 裁切）和**可滚动的溢出容器**与新的自适应方案合并共存。

### 下载

[v1.0.0-m24 的 Release](https://github.com/0Sakura721/MAICM/releases/tag/v1.0.0-m24 的 Release)（约 240 MB，arm64-v8a）

---

## [v1.0.0-m23] — 2026-11-08

**导出功能在手机上一直是坏的。** 课程 ZIP、PPTX、独立 HTML、讲稿——全部静默失败，一个文件都没产生。

### 原因

页面用 `file-saver` 保存文件：它创建一个 Blob URL，然后点击一个带 `download` 属性的锚点。WebView 会**直接丢掉这个点击**——它没有自己的下载管理器，`blob:` 也不会经过 `DownloadListener`。

所以那些导出函数全跑完了、没报错、什么也没留下。

### 修复

壳层提供了一条桥：

- 每次页面加载后注入一小段脚本，在**捕获阶段**监听带 `download` 的锚点点击（早于锚点自己的跳转处理），从 `URL.createObjectURL` 建立的映射里取回 Blob，读成 base64 交给 `COGNARAFiles.save`。
- Activity 用 `ACTION_CREATE_DOCUMENT` 询问保存位置，然后在工作线程写入。**不需要存储权限**——选择器只授予所选那一个文件的写权限。

两个有意为之的限制：数据以 base64 跨桥（这是该接口能可靠传输的类型），所以超过约 70 MB 的文件会被拒绝并给出提示，而不是 OOM；注入是幂等的、桥不存在时静默退出，同一个页面在普通浏览器里照常工作。

### 导入不需要改动

它本来就是通过 WebView 自己的文件选择器读取，一直可用。

### 现在的用法

- **导出课程**：课件页面顶部的导出菜单 → 「课程压缩包」。会弹出系统保存对话框，存到下载目录、网盘或 SD 卡都行。
- **导入课程**：课程列表头部的导入按钮 → 选择 `.zip`。导入会分配新 ID，不会覆盖已有课程。

### 下载

[v1.0.0-m23 的 Release](https://github.com/0Sakura721/MAICM/releases/tag/v1.0.0-m23 的 Release)（239 MB，arm64-v8a）

---

## [v1.0.0-m22] — 2026-11-08

悬浮设置按钮重做。检查时发现**拖动功能从来没能工作过**。

### 修复

- **拖动完全无效**。`onTouch` 在 `ACTION_DOWN` 返回了 `false`，手势在开始前就结束了——父容器继续持有事件流，`ACTION_MOVE` 永远不会送到这个 View，唯一有反应的只有透明度变化。

  现在按下即消费事件，并在手势期间请求父容器不要拦截；没有移动的按压通过 `performClick()` 还原成它本来该是的那次点击。

- **⚙ 字符在不同设备上长得不一样**。这个码位会被映射到 emoji 字体，形状、颜色都不同，有时直接是缺字方框。改成代码绘制：八个齿由内外半径交替生成，中心镂空，尺寸和颜色都由代码给定，不需要按密度做资源。

- **可以把按钮拖出屏幕**。旧逻辑只挡住左边和上边，往右或往下拖就能把它停在窗口外——在视图树里存在、看不见、也抓不回来。现在两个方向都按父容器的实测尺寸约束，恢复保存的位置时同样约束（横屏存下的坐标在竖屏可能已经在屏幕外）。

- **松手后吸附到最近的侧边**。中间那一列是正在阅读的内容，不该被挡住；吸附也让停靠位置变得可预期，而不是手指抬起时在哪就是哪。

- **点击区域只有齿轮大小**。容器原来是 `WRAP_CONTENT`，而它装着一个固定尺寸的齿轮，于是测量出来就是齿轮的大小，不是拖拽算术假设的 44dp。现在显式设为 44dp 方块。

### 下载

[v1.0.0-m22 的 Release](https://github.com/0Sakura721/MAICM/releases/tag/v1.0.0-m22 的 Release)（239 MB，arm64-v8a）

---

## [v1.0.0-m21] — 2026-11-07

内嵌 WebView 的几个显示问题。四个都是只在手机上才出现的。

### 修复

- **交互课件内容小到看不清**。生成页面按 1280×720 的固定画布编写，且没有 viewport meta，缩放是唯一的适配手段。桌面面板缩到 0.5 仍然清晰；手机槽位只有约 360 CSS 像素宽，纯拟合得到 **0.28**——16px 的字渲染成 4.5px，等于一片看不清的灰。

  宽度小于 600px 的槽位现在有 **0.7 的下限**：手机看到的是**能看清、可以滑动**的内容，而不是「完整但没人读得懂」的缩略图。桌面槽位保持纯拟合——放大只会让画布越出自己的边框。

  配套改了裁切：外层容器改为可滚动，并加了一层按缩放后尺寸撑开的定位层。因为 `transform: scale` 不产生滚动范围，没有这层的话，放大后多出来的部分根本到不了。

- **软键盘遮挡内容**。外层是 `position: fixed` 且按布局视口测量，键盘一弹起（交互页面里常常自带输入框），场景底部就压到键盘下面。现在按 `visualViewport` 裁切，并跟随它的 resize/scroll 事件。

- **系统字号放大撑破布局**。Android 的系统字体大小会被 WebView 继承为 text zoom。用户调到 130% 时，标题换行、按钮溢出、卡片重叠——而页面看不到这个设置，也就无法适配。现在固定为 100%。

- **强制深色叠加**。App 有自己的主题开关（浅色/深色/跟随系统）并自行绘制两套配色。Android 12+ 的算法深色再叠一层，会产生二次反转的文字和不可读的配色对。现在不再允许。

### 另外两处

- **iframe 池容量跟随设备内存**（2GB 及以下保留 1 个、4GB 保留 2 个、以上 3 个）。每个条目是一个活的 iframe 带独立 JS 堆，容量是内存决策而非体验决策。WebView 在内存紧张时会回收整个文档，症状是**空白场景而非报错**。
- **WebView 底色改为页面自身的背景**。每次导航时闪白，启动阶段还会盖住启动页。

### 验证

`tests/scene-renderers` 与 `tests/store` 全量 260 个测试通过，另加两条针对手机窄槽位的断言。

### 下载

[v1.0.0-m21 的 Release](https://github.com/0Sakura721/MAICM/releases/tag/v1.0.0-m21 的 Release)（约 240 MB，arm64-v8a）

---

## [v1.0.0-m20] — 2026-11-07

模板修好后，生成终于真的跑起来了——然后撞到下一个 bug。

### 修复

- **`The step was interrupted too many times`**。生成 worker 每拿到一个 run，立刻就放弃它，租约被反复接管，超过上限就暂停。

  原因在我的 PGlite 兼容层：**每条 DML 的 `rowCount` 都返回 0**。它用的是 `rows.length`，对 SELECT 正确，但 INSERT/UPDATE/DELETE 不带 `RETURNING` 时根本不返回行，所以恒为 0。PGlite 其实把受影响行数放在 `affectedRows` 里，我从没读过。

  这个数字不是给日志看的。`heartbeatGenerationRun` 用下面这条语句续租，并把 `rowCount === 0` 当作「租约已丢」：

  ```sql
  UPDATE generation_runs SET lease_heartbeat_at = $4
   WHERE id = $1 AND lease_worker_id = $2 AND lease_generation = $3
  ```

  于是 worker 每次续租都以为失去了租约，主动放弃；run 被重新接管，如此重复到 `maxTakeovers`。**生成本身一直是好的**，杀死它的是这个假的失败信号。

  `SELECT` 继续用返回行数，DML 改用 `affectedRows`。自检脚本新增五条断言覆盖这些语义。

### 验证

```
--- rowCount ---
update/miss, select, insert, delete: 1, 0, 1, 1, 1 (want 1, 0, 1, 1, 1)
PASS
```

### 下载

[v1.0.0-m20 的 Release](https://github.com/0Sakura721/MAICM/releases/tag/v1.0.0-m20 的 Release)（239 MB，arm64-v8a）

---

## [v1.0.0-m19] — 2026-11-07

**`Prompt template not found` 的真正原因找到了。** 之前四版都在检查「文件在不在」，而文件一直都在。

### 真正的原因

`@openmaic/generation` 用 `import.meta.url` 推算模板目录：

```js
const DEFAULT_PROMPTS_DIR = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
```

模块保持自己的 URL 时，`../..` 正好是包根，那里有 `templates/`。但 Turbopack 把这个包**编译进了 chunk**，并把表达式改写成：

```js
{ get url() { return e.F("packages/@openmaic/generation/dist/prompts/loader.js") } }
```

设备上这个虚拟路径的 `../..` 落在 `.next/server`，那里没有模板。

**决定性证据**：解开已发布的 payload，`requirements-to-outlines` 只出现在 `.next/server/chunks/` 下，从未出现在 `node_modules/@openmaic/generation/` 里；而 13 个模板目录安安静静躺在 payload 里，没人读。

### 修复

- 加载器先读 `OPENMAIC_GENERATION_PROMPTS_DIR`，Android 运行时把它设为包的真实目录。
- **CI 新增 probe**：在 payload 自己的树里让包实际构建一次 `requirements-to-outlines` prompt。之前所有检查都在问「文件在不在」，答案一直是「在」。

### 验证

```
[openmaic-mobile] generation prompts: .../node_modules/@openmaic/generation/templates
[verify-runtime] prompt templates resolve: resolved 17536
[verify-runtime] PASS
```

这个 probe 第一次跑失败在 `nanoid`——它 import 了包根，把 scene generator 的依赖也拖了进来（Next bundle 里有，裸 node 里没有）。改成直接 import `dist/prompts/index.js` 后正常。

### 下载

[v1.0.0-m19 的 Release](https://github.com/0Sakura721/MAICM/releases/tag/v1.0.0-m19 的 Release)（约 240 MB，arm64-v8a）

---

## [v1.0.0-m18] — 2026-11-06

**引擎例行更新到 v1.4.1。** 49 个提交合入，无冲突。

### 这一版带来的

- **PBL v3 的一批修复**：学习报告显示项目成果、教学工具负载瘦身、里程碑选择在预览中可见、测验选项表述、Tests/Quiz 滚动跟随、Java 应用预览、课程删除后回收沙箱、教学反馈与 IDE 读取错误恢复。
- **课程级撤销时间线**：手动编辑和 agent 编辑都可回溯。
- **共享沙箱**：任何已准入的 owner 都能使用。
- **未编目模型的 thinking 开关**：不再依赖模型目录里的固定字段。

### 合并检查

| 项目 | 结果 |
|---|---|
| 冲突 | 无 |
| `tsc --noEmit` | 0 错误 |
| `next.config.ts`（`serverExternalPackages`） | 引擎侧未改动 |
| workspace 包 | 结构未变，仍是 7 个 |
| 我们的 6 处移动端修补 | 全部保留 |

引擎新增了一个构建步骤 `prepare-code-editor.mjs`，把 Monaco 编辑器复制到 `public/code-editor/vs`。CI 用的 `pnpm build` 已包含它，`public/` 也完整进 payload，无需额外处理——这是 APK 从 224 MB 涨到 240 MB 的原因之一。

### 构建验证

上一轮修好的模板问题在合并后依然正常：

```
[payload] @openmaic/generation templates: 13 entries
[payload] PBL prompts: 7 found
[payload] skill sets: 2 found
[verify-runtime] PASS
manifest assertions passed
```

### 下载

[v1.0.0-m18 的 Release](https://github.com/0Sakura721/MAICM/releases/tag/v1.0.0-m18 的 Release)（240 MB，arm64-v8a）

> PBL v3 改动较大，这一版的启动与建课已在 CI 验证，但完整的项目式学习流程还没有在真机上跑过。用到该功能时请留意。

---

## [v1.0.0-m17] — 2026-11-06

**`Prompt template not found` 这次真的修好了。** m16 的 APK 是 400 MB 且仍然缺模板，这一版 225 MB 且模板齐全。

### m16 为什么还是不行

三个连锁错误，全都在我自己写的 workspace 复制逻辑里：

1. **解构写错**。`'@openmaic/dsl'.split('/')` 只有两段，而 `[, scope, name]` 把 `name` 取成了 `undefined`，`path.join` 对每个包都抛错。外面是 `catch { continue }`，于是 7 个包全被静默跳过——**构建日志看起来一切正常**。

2. **包根被跳过**。`path.relative(dir, dir)` 是空字符串，不在 `files` 白名单里，于是 `copyTree` 连目录都没创建。

3. **复制范围失控**。整目录复制会带进包自己的 `node_modules`（`@openmaic/storage` 拉 AWS SDK，`dereference` 把每条链接展开成完整副本），APK 从 221 MB 涨到 400 MB。

### 修复

- 按 `package.json` 的 `files` 白名单复制顶层条目，加上 `main`/`module`/`types` 指向的目录；
- 包根不参与名称过滤；
- 已存在的文件不覆盖，但 `templates`/`snippets`/`prompts-pbl` 例外——tracer 的副本会漏掉它们；
- workspace 复制同样套用 `pg`/`sharp` 替换规则；
- 解析 workspace 包时同时尝试 `node_modules/@scope/name` 和 `packages/@scope/name`；
- **解析失败不再静默**，会把原因写进构建日志。

### 构建实测

```
[payload] after copy @openmaic/generation: LICENSE|dist|package.json|prompts-pbl|snippets|templates
[payload]   templates: code-content, diagram-content, game-content, ..., requirements-to-outlines, ...
[payload] @openmaic/generation templates: 13 entries
APK 225 MB   ← 之前 400 MB
```

`requirements-to-outlines` 就在那 13 项里，它正是设备上报错时找不到的那个。

### 下载

[v1.0.0-m17 的 Release](https://github.com/0Sakura721/MAICM/releases/tag/v1.0.0-m17 的 Release)（225 MB，arm64-v8a）

---

## [v1.0.0-m16] — 2026-11-06

**真正修好 `Prompt template not found`。** m13 和 m14 都以为修了，其实都在修错的地方。

### m13/m14 错在哪

我检查的是 `lib/prompts/templates`，那里有 3 个模板。但报错的 `requirements-to-outlines` **不在那里**——它属于 `@openmaic/generation` 包自己的 `templates/` 目录，由包内的 `outline-generator.ts` 读取。

更糟的是断言写法：把两个目录的数量**相加**，于是 `lib/prompts` 的 3 个让检查通过了，而包的模板目录根本不存在。断言本身在掩盖问题。

### 真正的三个原因

1. **`@openmaic/generation` 没有进 payload**。7 个 workspace 包（`dsl`/`editor`/`generation`/`importer`/`renderer`/`storage`/`geometry`）都是 pnpm 符号链接指向 `packages/`，Next 的 tracer 把它们当项目代码而非依赖，是否随拷贝保留取决于它的判断。

2. **`resolvePackageDir` 解析不了它们**。`@openmaic/generation` 没有根 `exports`，`require.resolve` 抛 `ERR_PACKAGE_PATH_NOT_EXPORTED`；pnpm store 里也找不到 workspace 包。所以复制循环每次都静默跳过——上一版日志里只有 `@openmaic/importer` 一个成功。

3. **tracer 的副本是残缺的**。`@openmaic/generation` 带着 `dist/` 进来，却缺 `templates/`；而存在性检查只看 `package.json`，于是判定「已存在」，补全的复制从不发生。

### 修复

- 按仓库布局直接解析 workspace 包（`node_modules/@scope/name` → `packages/…`），不依赖 `require.resolve`。
- 用包自己 `files` 字段里声明的目录逐一比对副本，缺什么补什么，只跳过 `package.json`。
- workspace 复制同样套用 `pg`/`sharp` 替换规则——否则会把 `@openmaic/storage/node_modules/pg` 这个真驱动又带回来。
- **断言改成逐目录、按必需模板名检查**，不再相加。

### 构建实测

```
[payload] added workspace packages: dsl, editor, generation, importer, renderer, storage, geometry
[payload] @openmaic/generation templates: 13 entries   ← 之前整个目录不存在
[payload] lib/prompts templates: 3 entries
[payload] PBL prompts: 7 found
[payload] skill sets: 2 found
[payload] verified: no real node-postgres or sharp anywhere in the payload
```

### 下载

[v1.0.0-m16 的 Release](https://github.com/0Sakura721/MAICM/releases/tag/v1.0.0-m16 的 Release)（221 MB，arm64-v8a）

---

## [v1.0.0-m15] — 2026-11-06

### 修复

- **生成课程报 `Cannot convert argument to a ByteString`**。完整报错是：

  ```
  Cannot convert argument to a ByteString because the character at
  index 7 has a value of 24403 which is greater than 255.
  ```

  `index 7` 正好是 `Bearer ` 的长度，`24403` 是「当」——**API 密钥里混进了中文字符**。HTTP 头的值要转成 ByteString，而该编码表示不了 U+00FF 以上的字符，所以 `new Headers(...)` 在请求发出前就抛了。

  问题在于保存时没有任何约束（`apiKey` 只是 `z.string()`），密钥存得很顺利，直到第一次调用模型才炸；而报错只给一个字符下标，完全无法让人联想到「是我填的密钥有问题」。

  现在两处都处理了：

  - **保存时拒绝**：密钥含 U+00FF 以上字符会当场报错，提示「API key 含有中文或其他非 ASCII 字符，请重新复制」。前后空白会 trim 而不是拒绝——粘贴时带换行很常见。
  - **调用时兜底**：`withoutEmptyBearer` 是所有服务商调用拼 authorization 头的地方，那里把同样的 TypeError 转成一句指明「API 密钥」的中文提示。检查生效前存进去的坏密钥仍然会在使用时失败，但至少知道原因了。

  （这并非手机特有，网页版同样会踩；只是本地部署里手动粘贴密钥更常见。）

### 下载

[v1.0.0-m15 的 Release](https://github.com/0Sakura721/MAICM/releases/tag/v1.0.0-m15 的 Release)（221 MB，arm64-v8a）

---

## [v1.0.0-m14] — 2026-11-01

把 m13 修的那两类问题**扫了一遍全仓库**——不是只修报出来的那两个地方。

### 修复

同一类缺陷：**运行时资源被当成文档丢掉**，以及**该长期存活的数据写进了会被替换的目录**。

- **PBL（项目式学习）的 prompt 全被丢掉**。`lib/pbl/v2/prompts/*.md` 被 `.md` 规则清空。这个加载器**没有降级路径**——`readPromptFile` 直接 `readFileSync`，没有 try/catch，所以项目式课程会在设备上抛异常，而不是安静地失败。
- **内置技能整个目录被丢掉**。`skills/` 在 `DROP_ROOT_DIRS` 里被整棵跳过。`skill-export.ts` 和 agent runtime 的 `skillsDir` 都读它，所以手机上的内置技能列表是空的。
- **课程媒体、上传材料、用量记录都写进 payload**。这三处默认落在 `<cwd>/data`，而 cwd 是会被整体替换的 payload 目录——每次升级都会清空。现在分别由 `OPENMAIC_CLASSROOMS_DIR`、`OPENMAIC_MATERIALS_DIR`、`OPENMAIC_USAGE_DIR` 指向应用数据目录。

### 顺带确认不是 bug 的几处

- `assets/` 仍然丢弃：它只在生成的视频 HTML 里作为路径出现，而视频导出依赖 `child_process`，这个运行时没有。
- `configs/` 仍然丢弃：是编进 bundle 的 TypeScript。
- 服务端 YAML 配置缺失时降级为「未配置」，本地部署就该如此。
- `/api/generate` 返回 404 是我调错了路径，根路由本来不存在。

### 构建期断言

装配脚本现在还会检查 PBL prompt 和技能集，缺一个就让构建失败。这轮实测：

```
[payload] prompt templates: 3 found
[payload] PBL prompts: 7 found      ← 之前是 0
[payload] skill sets: 2 found       ← 之前是 0
```

### 下载

[v1.0.0-m14 的 Release](https://github.com/0Sakura721/MAICM/releases/tag/v1.0.0-m14 的 Release)（221 MB，arm64-v8a）

---

## [v1.0.0-m13] — 2026-11-01

修复生成课程必然失败、以及升级后已保存密钥全部失效。两者同源：**放在代码目录里、却必须长期存活的东西**，被当成了可以随意替换的。

### 修复

- **生成课程报 `Prompt template not found`**。装配 payload 时会丢掉所有 `.md` 文件，而 prompt 模板恰恰是 Markdown（`lib/prompts/templates/<id>/system.md`，以及它们 include 的 snippets）。`loadPrompt` 把「文件不存在」当成「没有模板」返回 `null`，于是生成被拒绝——不崩溃、不报错，只是走到一半失败，所以连着三个版本发出去都没被发现。

  验证方式：解开 m12 的 APK，`payload.zip` 里 `templates/*/system.md` 的数量是 **0**；而 Next 自己的依赖追踪清单列出了 329 个 `.md`，它一直认为这些是运行时资源。

  `templates/` 与 `snippets/` 目录下的 Markdown 现在按数据保留。装配脚本新增断言：一个模板都找不到就让构建失败，不让它再静默分发。

- **升级后已保存的 API 密钥全部失效**。日志原话：

  > OPENMAIC_SECRET_KEY is not set and …/instance-secret.key does not exist, but the database holds 1 provider key(s) sealed under an earlier instance secret.

  加密用的实例密钥被写到了 `payload/data/instance-secret.key`，而**更新会整体替换 payload 目录**。每次升级，之前存下的密钥就再也打不开，只能重新输入。

  运行时现在自己生成 `OPENMAIC_SECRET_KEY` 并存在数据库旁（`files/openmaic/instance-secret.key`，跟着备份走）。只在首次生成，之后复用——换掉它正是让已存密钥打不开的原因。

### 下载

[v1.0.0-m13 的 Release](https://github.com/0Sakura721/MAICM/releases/tag/v1.0.0-m13 的 Release)（221 MB，arm64-v8a）

> 从 m12 升级后，m12 时期保存的密钥已无法恢复（加密它的密钥随旧 payload 一起被删了），需要重新输入一次。之后的升级不会再有这个问题。

---

## [v1.0.0-m12] — 2026-11-01

修复「保存并启用」必然失败的问题（m1 起就存在、一直没人走到的路径），并加入应用内更新检查。

### 修复

- **保存任何模型密钥都返回 500**。真机日志直接指出了原因：

  ```
  EACCES: permission denied, link
    '.../data/instance-secret.key.<pid>.<hex>.tmp'
    '.../data/instance-secret.key'
  PUT /api/model-config -> 500 44ms
  ```

  加密密钥需要「实例密钥」，而这个文件第一次创建时用 `fs.linkSync()` 做原子发布。**Android 的 SELinux 策略禁止应用在私有目录创建硬链接**，于是第一次保存就失败。前端看到 500 会报「响应丢失，请重新加载确认」——因为 500 在客户端语义里是「可能存了也可能没存」。

  `link` 被拒（`EACCES`/`EPERM`）时改用 `renameSync`。内容已 fsync 并回读校验，「不会出现半写文件」这个性质不变；放弃的只是 `link` 的独占语义（多实例同时启动时只有一个能赢），手机上单实例不涉及。另外加了存在性检查：文件已存在就读它，**绝不覆盖**——覆盖会让已加密的密钥全部打不开。

  （此前用 curl 测 provider 能成功是因为没带 `apiKey`，不触发加密，所以碰不到这个文件。）

- **设置弹窗在手机上只剩半屏，右侧被裁**。弹窗是 `left: 50%` + `-translate-x-1/2` 居中的固定盒子，宽度靠 `max-w-3/4`；它的全屏变体挂在 `data-mobile` 上，而这个标志来自 `matchMedia('(max-width: 767px)')`。在提高了显示密度的设备上该查询不匹配，桌面盒子留在窄屏上，两边溢出——导航栏和「模型服务」标签被挤到屏幕外，用户根本点不到。

  现在弹窗在任何屏幕上都不超过视口：`max-width: calc(100vw - 16px)`。宽屏上这个上限永远不生效（弹窗本来就比视口窄），窄屏上则把溢出变成可见可用。

- **强制桌面视口**。移除了 `setUseWideViewPort(true)` / `setLoadWithOverviewMode(true)`——它们让 WebView 按标称桌面宽度排版再缩放，与页面自己声明的 `width=device-width, initial-scale=1` 相冲突。

### 新增

- **应用内检查更新**（数据菜单 → 应用设置）。此前想知道有没有新版本，只能自己去 Releases 页翻。现在设置里有三项：
  - **立即检查更新**：手动检查，会明确告知「已是最新」「有新版本」或失败原因。
  - **每次启动检查更新**：默认关闭。开启后启动时静默查询，只在真的发现新版本时弹窗——没人要求的检查不该打断一节课。
  - **接收哪个版本**：正式版 / 预览版。正式版忽略预发布构建；预览版一并考虑。**目前所有已发布构建都是预发布版，所以「正式版」暂时查不到任何更新**，想跟进最新修复请选「预览版」——设置界面里直接写了这句话，不必自己猜。

  实现取向上刻意保守：只读 GitHub 公开的 Releases 接口，不需要账号、不带令牌、不发送任何使用数据；没有 `.apk` 资产的 release 不算更新；下载链接优先取匹配本机 ABI 的资产。

  版本比较把 tag 折算成 `主版本 * 1e6 + 里程碑号`。只比 milestone 会让 `v2.0.0-m3` 被判为比 `v1.0.0-m11` 更旧，从而藏掉整个新大版本线。分支构建的版本名是 `0.0.0-<ref>`，排在所有 release 之下，避免把一个本地构建当成「可更新的旧版本」。

### 验证

真机 PEGM10（Android 13 / arm64-v8a）上：

| 操作 | 结果 |
|---|---|
| 首次保存 Token Plan 密钥（创建 instance-secret.key） | 200 / 135 ms |
| 第二次保存（读取已有密钥） | 200 / 89 ms |
| 密钥加密落库 | `key: {set: true, mask: "…cdef"}` |
| 设置弹窗 | 全宽，导航标签可见 |
| 检查更新 · 正式版通道 | 「已是最新」（预发布构建不提示） |
| 检查更新 · 预览版通道 | 查到 v1.0.0-m11，显示版本与更新日志 |

### 下载

[v1.0.0-m12 的 Release](https://github.com/0Sakura721/MAICM/releases/tag/v1.0.0-m12 的 Release)（221 MB，arm64-v8a）

---

## [v1.0.0-m11] — 2026-11-01

第一个在**真机**上从头到尾走通的版本。此前所有验证都在 x86_64 模拟器上，而模拟器自身的转译层会制造假故障（见下面的「关于模拟器」）。

### 修复

- **设置按钮压住输入框**。m10 把它移到左下角后，它在 96dp 高度上正好盖住首页「输入学习主题」的输入框。抬到 220dp，一行输入框加导航栏都能让开。顺带处理了一个隐患：旧版本保存过的拖动位置会盖过新默认值，落在底部 200dp 内的保存位置现在启动时丢弃。

### 真机实测

设备 V2352GA（Android 16 / arm64-v8a）：

| 项目 | 结果 |
|---|---|
| 首次启动 | 约 5 秒，数据库 2.9 秒 |
| 连续重启 3 次 | 3/3 正常 |
| 保存模型配置 | 123 ms |
| 局域网地址写入 | 98 ms，`http://192.168.1.6:1234/v1` 被接受 |

### 关于模拟器

在 MuMu（x86_64 + Houdini 转译层）上，同一份 payload 会随机崩在 `Invalid package config …/package.json`，每次报的文件都不同，而手动 resolve 同一个文件又能成功，日志里还出现 `FORTIFY: pthread_mutex_lock called on a destroyed mutex`。这些在原生 arm64 上一次都没出现。**模拟器上的此类崩溃不是应用缺陷**，不必再按包名逐个排查。

### 下载

[COGNARA-M-v1.0.0-m11-94b9c94.apk](https://github.com/0Sakura721/MAICM/releases/download/v1.0.0-m11/MAICM-M-v1.0.0-m11-94b9c94.apk)（221 MB）

---

## [v1.0.0-m10] — 2026-11-01

### 修复

- **设置入口藏得看不见**。真机抓到的视图层级是 `bounds=[616,64][704,152]`——那个齿轮正好压在页面自己的显示设置按钮上，还是 55% 透明的白底圆，看起来像工具栏的一部分。挪到左下角、90% 不透明、加 2dp 描边和 4dp 阴影。拖动和位置记忆不变。
- **请求失败在日志里没有对应记录**。加了逐请求日志：写请求和轮询路由记录状态码与耗时，响应套接字中途断掉记成 `ABORTED`——正是设置客户端显示「响应丢失」时该有的那种形状。

### 新增

- 服务端请求日志，页面上看到的错误终于能在 logcat 里找到对应行。

### 下载

[COGNARA-M-v1.0.0-m10-c4bce86.apk](https://github.com/0Sakura721/MAICM/releases/download/v1.0.0-m10/MAICM-M-v1.0.0-m10-c4bce86.apk)（221 MB）

---

## [v1.0.0-m9] — 2026-11-01

修复保存设置时卡死的问题。

### 修复

- **保存模型配置报「响应丢失，请重新加载确认」**。PGlite 只有一个会话，而 `pg` 兼容层没有对事务做串行化：保存时服务端开事务、拿 owner 咨询锁、`SELECT … FOR UPDATE`，后台的生成任务可能已经在另一个事务里。两个事务在同一条会话上交错，第二个 `BEGIN` 撞上第一个，一方持有的锁阻塞另一方，而这个等待永远等不到——请求挂到 WebView 放弃为止。连续点击只会多挂几个事务，所以越点越糟。

  现在事务是临界区：`BEGIN` 取锁，`COMMIT`/`ROLLBACK` 释放，事务中途被丢弃的客户端也会释放。**普通语句故意不排队**——第一版让它们也等，结果在「保存事务开着时后台查询」这个最常见的场景下自死锁（已实测确认会挂）。

### 验证

真实存储层上跑过：3 个并发事务、回滚、事务内普通查询、连点 5 次保存，全部完成。连点场景从挂起变成 21 ms 内全部成功。

### 下载

[COGNARA-M-v1.0.0-m9-37af79b.apk](https://github.com/0Sakura721/MAICM/releases/download/v1.0.0-m9/MAICM-M-v1.0.0-m9-37af79b.apk)（221 MB）

---

## [v1.0.0-m8] — 2026-11-01

### 修复

- **页面内容被状态栏遮住**。Android 15（targetSdk 35+）默认 edge-to-edge，窗口延伸到状态栏下方、WebView 在其后绘制，于是页面的工具栏和弹窗渲染到时钟和挖孔摄像头底下——Token Plan 弹窗的上沿就被挖孔切掉。页面是面向桌面的 Web 应用，虽然定义了 `--safe-area-*` 变量却从未使用，也没设 `viewport-fit=cover`。修法在壳层：根布局按真实的系统栏 + 挖孔 + 键盘 insets 加内边距。

  含 `ime()` 是因为 edge-to-edge 下 `adjustResize` 失效、键盘改成 inset 送达；不加的话页面自己的输入框会被键盘盖住。insets 在加完 padding 后被消费，避免在页面内二次应用。API 30 以下直接跳过——那些版本系统栏本来不透明、键盘本来会 resize。

- **设置界面找不到**。此前只有两条路：长按启动页标题（页面加载后启动页就没了），或常驻通知的「数据备份」按钮（用户拒绝通知权限就完全没有）。新增两个看得见的入口：启动页的「应用设置」按钮，以及页面加载后右上角的半透明齿轮。

### 下载

[COGNARA-M-v1.0.0-m8-b9102ac.apk](https://github.com/0Sakura721/MAICM/releases/download/v1.0.0-m8/MAICM-M-v1.0.0-m8-b9102ac.apk)（221 MB）

---

## [v1.0.0-m7] — 2026-10-31

第二个可正常使用的版本。m6 之上新增两项，均在模拟器上验证。

### 新增

- **启动实时进度**。启动页逐阶段显示服务端在做什么——解压、准备环境、打开数据库（含耗时）、加载服务端、监听端口——旁边有每秒刷新的「已等待 N 秒」计数。实现方式：Node 侧按阶段输出 `OPENMAIC_STATUS` 行，JNI 日志管道识别前缀后回调到 Activity（JVM 与方法 ID 在 `JNI_OnLoad` 缓存，回调前先切 UI 线程；服务就绪后新状态被忽略，失败文本会冻结全部更新）。此前首启是 30–60 秒的静态转圈，看起来像卡死。
- **局域网模型服务开关**（数据菜单 → 应用设置）。SSRF 守卫默认拒绝私网/回环目标，`http://192.168.x.x` 的本地模型服务（LM Studio、Ollama、llama.cpp）加不进去。开关默认关闭，持久化在数据目录（随备份走），启动时读入并设置守卫本来就读的 `ALLOW_LOCAL_NETWORKS` 环境变量，改后重启生效。守卫代码本身零改动——云元数据等永远禁止的目标仍然禁止。

### 下载

[COGNARA-M-v1.0.0-m7-384ee97.apk](https://github.com/0Sakura721/MAICM/releases/download/v1.0.0-m7/MAICM-M-v1.0.0-m7-384ee97.apk)（221 MB）

---

## [v1.0.0-m6] — 2026-10-31

**第一个在 Android 上真正跑通的版本。** 设备实测：数据库打开、服务监听、`GET /api/health` 200、建课 201、读回一致。

### 修复

- **`require` 任何包都失败的根因**（m4/m5 一直崩在这里）：nodejs-mobile 的 Node 用 simdjson 解析 `package.json`，而该构建在文档超过约 190 字节时解析失败，错误一律报成 `ERR_INVALID_PACKAGE_CONFIG` 且不说明原因。payload 里每个真实 manifest 都远超此限，于是所有裸包名 require 全挂，相对路径 require 和 `fs.readFileSync` 正常——症状是服务起来了、数据库开了、然后 import 时死掉。修复：装配时把每个 manifest 收缩到 190 字节以内，只留解析器读的字段（`name`/`version`/`type`/`main`/`exports`，放不下则丢 `exports`）；466 个被收缩，1.2 MB 元数据移除；任何一个收缩不进去构建即失败。排查中排除的三个错误假设（ESM loader 钩子、单纯文件大小、字段内容）记录在提交 `74985e82`。

### 下载

[COGNARA-M-v1.0.0-m6-74985e8.apk](https://github.com/0Sakura721/MAICM/releases/download/v1.0.0-m6/MAICM-M-v1.0.0-m6-74985e8.apk)（221 MB）

---

## [v1.0.0-m5] — 2026-10-31

**在 arm64 真机上不可用**——崩溃根因直到 m6 才定位。此版本包含的修复与策略保留：

### 变更

- **arm64 成为唯一目标**：workflow 默认 `arm64-v8a`；`all` 选项标注为模拟器专用；tag 构建在打包了非 arm64 的 APK 时直接失败，防止 360 MB 三 ABI 包被挂到 Release。
- Next 改经 `require` 加载（与 standalone server 相同路径），减少导入路径上的环节。当时误以为这能修设备崩溃——真正的根因（simdjson 大小上限）在 m6 定位。

### 下载

[COGNARA-M-v1.0.0-m5-f3666b2.apk](https://github.com/0Sakura721/MAICM/releases/download/v1.0.0-m5/MAICM-M-v1.0.0-m5-f3666b2.apk)（221 MB）

---

## [v1.0.0-m4] — 2026-10-31

两个只在真机上才会暴露的缺陷的修复（对照 [DSHA](https://github.com/DSH-APP/DSHA) 的做法发现），CI 全绿但此版本在设备上仍不可用（崩在 m6 修复的 simdjson 问题上）。

### 修复

- **切后台即停服**。运行时是本进程内的 Node 线程，Android 在用户切走后几秒内就冻结后台进程——生成中断、SSE 停摆。新增前台服务 `ServerKeepAliveService`（`dataSync` 类型）持有进程，partial WakeLock 持有 CPU。回到前台时检查端口，进程被杀则明确告知，而不是留给用户一页死按钮——`node::Start` 每进程只能运行一次，原地复活不可行。
- **WebView 连不上本地服务**。targetSdk 36 默认禁明文 HTTP，而整个 UI 就是 WebView 加载 `http://127.0.0.1`。新增 network security config，只对 `127.0.0.1`/`localhost` 放行明文，其余保持安全默认。

### 新增

- **数据导出/恢复**。`allowBackup` 是关的（payload 与数据库远超自动备份配额，部分恢复比不恢复更糟），重装或换机本会丢掉全部课程。导出为 zip；恢复先暂存、写完才原子替换，选到截断文件不会两边都丢。入口在常驻通知的「数据备份」动作与启动页标题长按。
- CI 新增打包后断言：用 aapt2 解码 APK 内的二进制清单，前台服务或明文放行缺失即构建失败——两者在设备上都是静默失败，读源码证明不了。

### 下载

[COGNARA-M-v1.0.0-m4-653b010.apk](https://github.com/0Sakura721/MAICM/releases/download/v1.0.0-m4/MAICM-M-v1.0.0-m4-653b010.apk)（221 MB）

---

## [v1.0.0-m3] — 2026-10-31

### 修复

- **payload 残留真实 sharp**。检查已发布的 m1 APK 发现 `node_modules/.pnpm/next@…/node_modules/sharp` 下有 sharp 源码——pnpm 还会把使用方的依赖嵌进 `.pnpm/<consumer>@<ver>/node_modules/<name>`，旧的裁剪规则只匹配了顶层和 `.pnpm/sharp@`。该路径可达：Next 自己的代码就在旁边，`require('sharp')` 会先命中它，真机上死于缺 libvips 绑定。改为按路径形状匹配 `…/node_modules/(sharp|pg)`，并新增打包后断言 `assertNoRealNativePackages`：payload 内任何位置出现真包（替身的版本号是 `0.0.0-mobile-shim`，一眼可辨）即构建失败。

### 下载

[COGNARA-M-v1.0.0-m3-4262951.apk](https://github.com/0Sakura721/MAICM/releases/download/v1.0.0-m3/MAICM-M-v1.0.0-m3-4262951.apk)（221 MB）

---

## [v1.0.0-m2]（未发布）

仅在 m1 与 m3 之间用于验证 sharp 裁剪修复的内部构建，未打 tag、未建 Release。

---

## [v1.0.0-m1] — 2026-10-31

**首个发布版本，不可用。** 留存作为教训：

### 已知缺陷（后续版本修复）

- payload 内 `node_modules/.pnpm/next@…/node_modules/sharp` 残留真实 sharp 源码 → 真机 `require('sharp')` 崩溃（m3 修复）。
- 切后台即停服、WebView 无法加载明文回环地址（m4 修复）。
- 所有裸包名 require 失败——当时未定位，实为 simdjson 大小上限（m6 修复）。
- 启动页无进度反馈（m7 修复）。

此版本的价值在于把「CI 全绿」和「设备可用」的差距全部暴露了出来：它发布后建立的 payload 断言、清单断言和设备冒烟脚本，正是后续每个版本能一次构建通过的原因。

### 下载

[COGNARA-M-v1.0.0-m1-e7a17ac.apk](https://github.com/0Sakura721/MAICM/releases/download/v1.0.0-m1/MAICM-M-v1.0.0-m1-e7a17ac.apk)（221 MB）

---

## 底层结构（v1.0.0 起始基线，随 m1 引入，此后基本未变）

安卓壳层的整体结构在 m1 一次性引入，之后的版本都是修补而非重构：

- **运行时**：nodejs-mobile 的 `libnode.so`（Node 24，来自 digidem 维护的构建），JNI 线程跑 `node::Start`；Next standalone 服务器由编程式 API 启动（`start-server` 需要 `child_process`，nodejs-mobile 没有）。
- **数据库**：PGlite（编译为 WASM 的 PostgreSQL）进程内运行，`pg` 由自写的 node-postgres 兼容层替代——PGlite 自带的 TCP 监听器会把并发事务死锁死。
- **sharp**：libvips 没有 Android 构建，payload 带一个读真实文件头、接受但跳过变换的替代实现。
- **UI**：WebView 加载 `http://127.0.0.1:7010`，无自有页面逻辑。
- **payload**：Next standalone 产物裁剪（去 source map、测试、营销资源、pnpm 虚拟目录）后压成单个 zip，App 首启解压到私有目录；466 个 `package.json` 收缩到 simdjson 能解析的大小。
- **CI**：单 job 构建 payload → 打包前在 x86 Linux 上真实启动一次 payload 并建课读回 → Gradle/NDK 编译签名 → aapt2 断言清单内含前台服务与明文放行 → artifact（尽力而为）+ tag 自动挂 Release。
