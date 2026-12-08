# UI 重构需求与设计规范（完整版）

- 状态：草稿，实验性重构
- 日期：2026-12-07
- 适用：Web 管理端（`web/`）与安卓收蛋 APP（`android/`）
- 验证级别：本文所有取值都是初值，**尚未在真实界面上渲染验证**；APP 部分在实现后也只能在模拟器上验证，届时注明“未经实物验证”

本文分两部分。第一部分是这次重构的需求和已经定下的取值；第二部分是《UI/UX 设计与开发规范》全文，逐章标出本项目的适配。两部分冲突时以第一部分为准。

---

# 第一部分 需求

## 1 背景与范围

1. 这是一次实验性的界面重构，不受之前的界面开发准则约束。与 `doc/开发规格/界面去AI味准则.md` 冲突的地方（例如圆角档位）以本文为准。
2. 可以改：颜色、字号、圆角、间距、图标、组件外观、页面布局。
3. 不改：业务流程、计价与算钱、单据字段、回传。需求仍以 v7 为准。
4. 照旧：重量单位是斤；先决条件靠交互表达，不靠“请先…再…”式文字。
5. 不迁框架：Web 仍是 Vue 3 加 `@ui-sdk/vue`，APP 仍是 Kotlin 加 XML View 加 Material 安卓组件库。

## 2 需求条目

### 2.1 视觉基调

视觉语言参照无印良品微信小程序：暖灰白底、炭黑文字、单一强调色。

- 强调色是勃艮第红，只用于选中态、关键数字和品牌标记。
- 主按钮用炭黑，不用红。
- 全部颜色按第 3.1 节的色板。
- 只借鉴配色和排版，不使用无印良品的标识、插画和名称。

### 2.2 状态表达

- 不设成功色。“已连接、已称、已保存”用炭黑文字加凹面底表达。
- 称重框“已记录”改成炭黑底、白字，和灰（空秤、锁住）、暖卡其（待拿下）、红（断开）分开。v7 4.4-2 写的是“绿色只表示已记录 / 完成 / 就绪”、6 章算例写“称重框变绿”；这里按 2026-12-07 用户的新要求去掉绿色，颜色语义不变：已记录、完成、就绪改由炭黑表达。偏离记在开发规格附录 E 的 UI-3 行。
- 导航上的红点（回传失败）与琥珀点（基准价没录全）按 v7 4.5-3 保留，红点用报错色，琥珀点取与暖卡其同色系的琥珀。
- 报错用亮正红，并且始终配文字。
- 警示用暖卡其，只给“待拿下”这类作业状态。
- 任何状态都不只靠颜色表达。

### 2.3 字体与排版

- 两端共用第 3.3 节的字阶，布局里不出现字阶以外的字号。
- 称重读数和金额大数字保持现有大小，它们是给一臂之外看的。
- 中文用系统字体；数字继续用项目里已有的等宽数字字体。
- 中文不加字距，按行首行尾禁则断行。
- Web 上数字、单位与汉字之间的间距由 `text-autospace` 处理，不手打空格。

### 2.4 形状与层次

- 圆角只有 4 和 8 两档，另有胶囊形。
- 不用渐变和装饰性阴影，阴影只给浮在页面之上的东西。
- 分组靠留白和细分隔线，不把每块都装进卡片，不在卡片里套卡片。
- 图标用同一套线性图标，线宽一致，不用表情符号。

### 2.5 两端一致

- Web 与安卓共用同一套设计令牌：颜色、字阶、间距、圆角、图标。
- 组件里不写色值和字号的字面量，一律引用令牌。
- 平台做不到的地方可以例外，例外要在交付说明里写明。

### 2.6 平台惯例

交互各自遵循平台现行规范，清单见第 5 节。

### 2.7 组件来源

- 不自造交互组件，不凭空发明样式。
- 每个组件和交互先按第 4 节的对照表找现成实现，按鸡蛋 APP 和 Web 的实际场景择优选用，再套用本项目令牌。
- 清单里其余资源只作设计参考，用到时逐项确认许可证。

### 2.8 动效

- 只做操作反馈、状态变化和层级切换，不做持续性和装饰性动画。
- 时长与缓动按第 3.6 节。
- 动画可以被打断，不因为动画没播完而挡住下一步操作。
- 系统开了“减少动态效果”时关掉非必要动画。

### 2.9 高级视觉效果

不使用液态玻璃、毛玻璃、Shader、粒子、3D 变换和视差。规范第 5.4 节写的是“允许在适当场景使用”，本项目是称重工具，没有适用的场景。

### 2.10 规范整份生效

第二部分的《UI/UX 设计与开发规范》整份生效：实现按第 9 章八步走，交付按第 11 章十项交，验收按第 10 章评分。适配只有各章标出的那几处。

### 2.11 先后顺序

1. 先做浅色版，两端都定稿。
2. 再做深色版，取值从第 3.2 节的初值起步。

## 3 设计令牌

### 3.1 颜色（浅色）

勃艮第红、炭黑、页面底三个值是从无印良品小程序截图上量出来的，其余是据此配的。

| 令牌 | 取值 | 用途 |
|---|---|---|
| 页面底 `bg` | `#f3f1ef` | 页面背景 |
| 卡面 `surface` | `#ffffff` | 卡片、弹层、输入框 |
| 凹面 `sunken` | `#f7f7f5` | 不可点的底、状态标签底 |
| 主文字 `ink` | `#3b3c43` | 标题、正文、主按钮底 |
| 主文字按下 `ink-press` | `#2b2c31` | 主按钮按下与悬停 |
| 次级文字 `ink-2` | `#66676d` | 说明、单位、标签 |
| 分隔线 `line` | `#e3e0dc` | 分隔线、卡片描边 |
| 控件描边 `edge` | `#9a9a9e` | 输入框、次按钮描边 |
| 强调 `accent` | `#7f0019` | 选中态、关键数字、品牌标记 |
| 强调按下 `accent-press` | `#66000f` | 强调色元素按下 |
| 强调浅底 `accent-bg` | `#f5ebec` | 选中行的底 |
| 报错字 `err` | `#cc2418` | 报错文字、报错描边 |
| 报错底 `err-bg` | `#fdecea` | 报错提示条 |
| 警示字 `warn` | `#6b4e16` | 作业状态文字 |
| 警示底 `warn-bg` | `#f1e9da` | 作业状态底 |
| 不可用底 `disabled-bg` | `#e7e5e1` | 不可用按钮 |
| 不可用字 `disabled-ink` | `#9a9a9e` | 不可用文字 |
| 强调上的字 `on-accent` | `#ffffff` | 炭黑或强调色底上的文字 |

对比度（按 WCAG 公式算出，未经渲染验证）：

| 组合 | 对比度 |
|---|---|
| 主文字在页面底上 | 约 9.7:1 |
| 次级文字在页面底上 | 约 5.0:1 |
| 强调色在页面底上 | 约 9.7:1 |
| 报错字在页面底上 | 约 4.9:1 |
| 报错字在报错底上 | 约 4.8:1 |
| 警示字在警示底上 | 约 6.4:1 |
| 白字在炭黑按钮上 | 约 11:1 |

### 3.2 颜色（深色，第二步，初值）

| 令牌 | 取值 |
|---|---|
| 页面底 | `#1c1c1f` |
| 卡面 | `#26272b` |
| 凹面 | `#2f3035` |
| 主文字 | `#ecebe8` |
| 次级文字 | `#a9a9ae` |
| 分隔线 | `#3a3b40` |
| 强调 | `#d9697c` |
| 报错字 | `#ff6b5e` |
| 主按钮 | 底 `#ecebe8`，字 `#1c1c1f` |

### 3.3 字阶

两端共用同一组字号，只是正文落在不同的档上。Web 单位是 px，APP 单位是 sp。

| 档 | 字号 / 行高 | Web 用途 | APP 用途 |
|---|---|---|---|
| 说明 | 12 / 18 | 表格辅助信息、标签 | 单位、标签 |
| 小 | 14 / 22 | 正文、表格、按钮 | 次要说明 |
| 中 | 16 / 24 | 小标题 | 正文、按钮、列表 |
| 大 | 20 / 28 | 页标题 | 区块标题 |
| 特大 | 28 / 36 | 金额 | 页标题、箱数 |
| 读数一 | 64 / 70 | 不用 | 金额 |
| 读数二 | 96 / 96 | 不用 | 称重读数 |

- 字重三档：正文 400，按钮和标签 500，标题和关键数字 600。不用 700。
- 中文字距为 0。
- Web 字体栈沿用现状：数字用随包的 Inter，中文落到 PingFang SC、Noto Sans SC、微软雅黑等系统字体。
- APP 中文用设备系统字体，数字用随包的 Inter。
- 所有数字用等宽数字。
- APP 字号用 sp，跟随系统字体缩放；两个读数档在放大后不得溢出。

现有代码里要收进字阶的散值：APP 布局里直接写的 16、24、26、30sp，`dimens.xml` 里的 13、15、17、18、19、22、26、34；Web 的 13、15、17、19、26、34、40px。

### 3.4 间距、圆角、边框

| 类别 | 取值 |
|---|---|
| 间距 | 4、8、12、16、24、32、48 |
| 圆角 | 小 4（输入框、标签、按钮），大 8（卡片、弹层），胶囊 999 |
| 细线 | 1，用 `line` 色，用于分隔和卡片描边 |
| 控件描边 | 1，用 `edge` 色，用于输入框和次按钮 |
| 焦点环 | 2，用 `accent` 色，离控件 2 |

### 3.5 阴影、透明度、层叠

| 类别 | 取值 |
|---|---|
| 阴影 | 只有一档，给浮层：`0 8px 24px rgba(59, 60, 67, 0.12)` |
| 遮罩 | 炭黑 50% |
| 按下叠加 | 炭黑 8% |
| 层叠顺序（Web） | 页面 0，吸顶 10，抽屉 20，对话框 30，提示 40 |

卡片、按钮、输入框都不带阴影。

### 3.6 动效

| 动画类型 | 时长 |
|---|---|
| 点击反馈 | 120ms |
| 悬停（仅 Web） | 120ms |
| 开关与小状态变化 | 200ms |
| 展开与折叠 | 250ms |
| 弹层、抽屉出现与消失 | 250ms |
| 页面切换 | 300ms |

缓动沿用项目现有的两条曲线：一般过渡 `cubic-bezier(0.23, 1, 0.32, 1)`，抽屉 `cubic-bezier(0.32, 0.72, 0, 1)`。以上都在规范第 6.2 节建议的范围内。

### 3.7 断点

| 端 | 档 | 范围 |
|---|---|---|
| Web | 手机 | 小于 640px |
| Web | 平板 | 640 到 1099px |
| Web | 桌面 | 1100px 及以上（沿用现有侧栏断点） |
| APP | 窄屏 | 小于 600dp |
| APP | 宽屏 | 600dp 及以上 |

Web 的主要使用场景是桌面对账，手机和平板档要求不溢出、能操作，不要求重排成另一套布局。APP 布局不写死宽度。

### 3.8 控件尺寸

| 控件 | Web | APP |
|---|---|---|
| 主按钮高 | 36，大号 44 | 56 |
| 次按钮高 | 36，小号 32 | 48 |
| 紧凑按钮 | 28 | 40，点击区补到 48 |
| 输入框高 | 36 | 48 |
| 列表或表格行高 | 44 | 56 |
| 最小点击区 | 24 | 48 |

### 3.9 图标

- 两端用同一套线性图标，首选 Lucide；许可证在引入时确认。
- 线宽 1.5，尺寸 16、20、24 三档。
- APP 把同一批图标导成矢量资源，不另选一套。
- 没有明确含义的图标配文字。

## 4 组件来源对照

选组件的顺序：项目已有组件，然后是下面的库，最后才在现成实现上定制。

| 场景 | Web | APP |
|---|---|---|
| 按钮、输入框、开关、单选多选 | `@ui-sdk/vue`；没有的取 Reka UI | Material 安卓组件库的 Button、TextField、Switch、Checkbox |
| 抽屉、对话框、下拉、弹出层 | `@ui-sdk/vue`；没有的取 Reka UI | BottomSheet、Dialog、Menu |
| 提示 | 现有的提示组件，行为对齐上面的库 | Snackbar |
| 列表、表格 | 语义化的原生表格 | RecyclerView 加分隔线 |
| 图标 | Lucide | Lucide 导出的矢量资源 |

- 焦点管理、键盘操作、无障碍属性一律来自库，不手写。
- 规范清单里的 shadcn/ui、Radix UI、Base UI 是 React 的，Compose 系列需要 Compose，在本项目只能当设计参考。
- 新增依赖要写明引入理由和许可证。

## 5 平台惯例清单

### 安卓

1. 内容让开状态栏和导航栏，全屏铺满时不被系统栏遮住。
2. 返回手势走系统回调，支持预测性返回。
3. 可点区域不小于 48dp，间隔不小于 8dp。
4. 按下有涟漪反馈；记录一箱、打印完成这类关键动作给一次触觉反馈。
5. 跟随系统字体缩放。
6. 底部弹层用于就地选择，不用居中对话框代替。

### Web

1. 所有操作键盘可达，焦点可见。
2. 有悬停态，鼠标指针形状正确。
3. 抽屉用于就地编辑，对话框只用于需要确认的动作。
4. 用语义化的标签，表格是表格，按钮是按钮。
5. 遵守 WCAG 2.2 AA。

## 6 界面状态

每个组件和页面按性质补全适用的状态：默认、悬停、按下、聚焦、选中、不可用、加载中、空、成功、报错、无权限、数据不全。

网络断开只做提示，不做离线功能和补传，这是开发规格 2.4 的既有决定。

## 7 验收与验证级别

- 以两端实际渲染的截图为准，逐页对照本文。
- Web 用浏览器打开真实页面检查三档宽度、控制台报错和布局溢出。
- APP 编译后在模拟器上截图，检查字体缩放、手势、返回和日志。
- 按规范第 10 章评分，评分依据写实际检查到的结果。
- APP 只在模拟器上验证的项目注明“未经实物验证”，尤其是室外强光下的可读性和戴手套操作。

---

# 第二部分 UI/UX 设计与开发规范（全文，附项目适配）

以下是规范原文。标“项目适配”的引用块是本项目的处理，其余照原文执行。

## 1. 设计目标

- 构建具有现代审美、高完成度、高辨识度的产品级 UI。
- 优先参考成熟产品、优秀设计作品和经过验证的开源实现。
- 避免直接使用 AI 默认生成的模板化界面。
- 在视觉美感、交互体验、功能效率和运行性能之间取得平衡。
- 根据业务场景选择设计语言，而不是将固定风格应用于所有项目。
- 优先复用成熟设计和开源组件，避免重复实现已有功能。

## 2. 设计资源库

### 2.1 完整页面与产品设计参考

用于研究页面布局、信息架构、视觉层级、导航系统和交互流程。

| 资源 | 地址 | 用途 |
|---|---|---|
| Kombai Gallery | https://kombai.com/gallery/ | Web 和移动端完整页面设计 |
| Pixlpin | https://pixlpin.com/ | 产品界面与交互流程 |
| Mobbin | https://mobbin.com/ | 成熟商业产品设计，免费访问受限 |
| Refero | https://refero.design/ | 高质量 Web 和移动端产品设计 |
| Lapa Ninja | https://www.lapa.ninja/ | 高质量网站设计 |
| Landingfolio | https://www.landingfolio.com/ | Landing Page 和营销页面 |
| Flowscope | https://0050piyush.github.io/flowscope/ | 移动端界面与交互流程 |
| Dinggao Design | https://dinggao.design/library | 高级视觉效果与交互设计，部分免费 |

> 项目适配：首要参考是无印良品微信小程序。本项目没有落地页和营销页，Lapa Ninja、Landingfolio 用不上。

### 2.2 Web 基础 UI 组件库

| 资源 | 地址 | 用途 |
|---|---|---|
| shadcn/ui | https://ui.shadcn.com/ | 基础组件、表单、导航、数据展示 |
| Radix UI | https://www.radix-ui.com/ | 无障碍交互与底层组件 |
| Base UI | https://base-ui.com/ | 无样式、高度可定制的组件 |
| Vercel UI | https://github.com/vercel-labs/ui | 底层 UI 交互行为参考 |
| Headless UI | https://headlessui.com/ | 无样式交互组件 |
| 21st.dev | https://21st.dev/ | 社区组件与页面设计，部分免费 |

> 项目适配：Web 是 Vue 3，上面多数是 React 库，只当设计和行为参考。代码来源是 `@ui-sdk/vue`，缺的取 Reka UI（https://reka-ui.com/）。

### 2.3 Web 高级视觉与动态交互库

| 资源 | 地址 | 用途 |
|---|---|---|
| React Bits | https://reactbits.dev/ | 动态背景、Shader、流体、粒子、文字动画 |
| Magic UI | https://magicui.design/ | 精致动画、Bento Grid、光效 |
| Codrops | https://tympanus.net/codrops/ | 实验性视觉、WebGL、3D 与高级交互 |
| Aceternity UI | https://ui.aceternity.com/ | 空间感、光束、视差、动态卡片 |
| Motion Primitives | https://motion-primitives.com/ | 高质量微交互与过渡动画 |
| Uiverse | https://uiverse.io/ | 按钮、开关、加载动画、CSS 特效 |
| Animata | https://animata.design/ | 动态组件与交互效果 |
| Motion | https://motion.dev/ | 布局动画、手势和物理动画 |
| GSAP | https://gsap.com/ | 复杂动画时间线与滚动动画 |
| Three.js | https://threejs.org/examples/ | 3D、WebGL 与图形渲染 |
| Shadertoy | https://www.shadertoy.com/ | Shader 与图形算法参考，许可逐项确认 |

> 项目适配：本项目不用高级视觉效果（第一部分 2.9）。动效只用 CSS 过渡，这一节的库不引入，只在微交互的时长和曲线上参考。

### 2.4 Android 原生 UI 设计资源

优先使用 Kotlin + Jetpack Compose 实现 Android 原生界面。已有项目采用其他技术栈时，不得未经授权进行框架迁移。

| 资源 | 地址 | 用途 |
|---|---|---|
| Material 3 | https://m3.material.io/ | Android 基础设计规范 |
| Material 3 Expressive | https://m3.material.io/ | 富有表现力的形状、色彩和动态交互 |
| Compose Samples | https://github.com/android/compose-samples | Google 官方完整应用示例 |
| Now in Android | https://github.com/android/nowinandroid | 产品级 Android 架构与界面 |
| Compose Unstyled | https://github.com/composablehorizons/compose-unstyled | 无样式、高度可定制的基础组件 |
| Composables | https://composables.com/ | Compose 组件与界面参考，部分付费 |
| Why Not Compose | https://github.com/ImaginativeShohag/Why-Not-Compose | 创意布局、自定义控件、动态交互 |
| Awesome Jetpack Compose | https://github.com/jetpack-compose/jetpack-compose-awesome | Compose 开源项目索引 |

> 项目适配：APP 是 XML View 加 Material 安卓组件库，按本节第一句不迁到 Compose。Material 3 当设计规范用；Compose 的各项只当参考。代码来源是 Material 安卓组件库的组件目录（https://github.com/material-components/material-components-android/tree/master/docs/components）。

### 2.5 Android 高级视觉与动画资源

| 资源 | 地址 | 用途 |
|---|---|---|
| Android Liquid Glass | https://github.com/Kyant0/AndroidLiquidGlass | 液态玻璃、背景折射、光学效果 |
| Haze | https://github.com/chrisbanes/haze | 背景模糊、半透明界面 |
| HypnoticCanvas | https://github.com/mikepenz/HypnoticCanvas | Shader、流体和动态渐变 |
| Cloudy | https://github.com/skydoves/Cloudy | 模糊和图形效果 |
| Compose Animations Examples | https://github.com/canopas/compose-animations-examples | 自定义动画、路径动画、动态控件 |
| Compose Animation | https://developer.android.com/develop/ui/compose/animation | 官方动画 API 与实现规范 |
| Android Graphics | https://developer.android.com/develop/ui/compose/graphics | Canvas、绘制、图形变换 |
| Android AGSL | https://developer.android.com/develop/ui/views/graphics/agsl | Android 原生 Shader 编程 |
| Rive | https://rive.app/ | 状态驱动的交互动画 |
| Lottie Android | https://github.com/airbnb/lottie-android | 矢量动画与状态反馈 |

> 项目适配：本项目不用高级视觉效果，这一节不引入。

### 2.6 AI Coding Agent 专用设计工具

| 资源 | 地址 | 用途 |
|---|---|---|
| shadcn MCP | https://ui.shadcn.com/docs/mcp | 搜索、获取和安装 UI 组件 |
| Magic UI MCP | https://magicui.design/docs/mcp | 搜索高级动画组件 |
| Frontend Inspo MCP | https://github.com/notsointresting/frontend-inspo-mcp | 跨组件库搜索设计及源码 |
| UI/UX Pro Max | https://github.com/nextlevelbuilder/ui-ux-pro-max-skill | 设计系统、字体、配色和 UX 决策 |
| UI Skills | https://github.com/ibelick/ui-skills | UI 实现规范及质量审查 |
| Ultimate UI | https://github.com/Julius-PC/ultimate-ui | UI 资源索引与 Agent Skills |
| Web Interface Guidelines | https://github.com/vercel-labs/web-interface-guidelines | Web 可用性、性能、无障碍审查 |

> 项目适配：这些是可选工具，不强制安装。要装的话先按第 3 章通用选择原则检查源码、权限和依赖。

## 3. 资源选择优先级

### Web 项目

- 页面设计：Kombai Gallery、Pixlpin。
- 基础组件：shadcn/ui、Base UI、Radix UI。
- 微交互：Motion Primitives、Motion。
- 高级视觉：React Bits、Codrops、Magic UI。
- 设计决策：UI/UX Pro Max。
- 质量审查：UI Skills、Web Interface Guidelines。

> 项目适配：基础组件换成 `@ui-sdk/vue` 和 Reka UI；微交互用 CSS 过渡；高级视觉不用。

### Android 项目

- 页面设计：Kombai Gallery、Pixlpin、Material 3 Expressive。
- 基础组件：Jetpack Compose、Compose Unstyled。
- 产品级实现：Compose Samples、Now in Android。
- 自定义组件：Why Not Compose。
- 动画交互：Compose Animation、Compose Animations Examples。
- 高级视觉：Android Liquid Glass、Haze、HypnoticCanvas。
- 图形渲染：Canvas、AGSL、RuntimeShader。

> 项目适配：基础组件换成 Material 安卓组件库；动画用视图系统自带的属性动画和 Material 过渡；高级视觉和图形渲染不用。

### 通用选择原则

- 优先选择具有可运行 Demo 和完整源码的资源。
- 优先选择支持 MCP、Registry、Skills 或 llms.txt 的资源。
- 优先选择 MIT、Apache 2.0、BSD 等宽松许可的实现。
- 区分免费浏览、免费使用、免费商用和开源许可。
- 对组件逐项确认许可证，不以整个网站的免费属性推断单个组件的使用权限。
- 不得绕过付费限制获取商业组件源码。
- 不得直接复制受版权保护的品牌素材。
- 安装第三方 MCP 或 Skills 前，检查源码、权限和依赖。

## 4. 设计系统

在正式实现 UI 前，建立或检查项目的统一 Design System。

### 4.1 Design Tokens

统一定义以下变量：

- Primary Color：主色。
- Secondary Color：辅助色。
- Accent Color：强调色。
- Background Color：页面背景。
- Surface Color：组件表面颜色。
- Text Color：主要及次要文字颜色。
- Semantic Color：成功、警告、错误、信息。
- Typography：字体、字号、字重、行高。
- Spacing：间距体系。
- Border Radius：圆角体系。
- Border：边框体系。
- Elevation：层级与阴影。
- Opacity：透明度体系。
- Motion Duration：动画时长。
- Motion Easing：动画缓动曲线。
- Breakpoints：响应式断点。
- Z-index：界面层级。

所有组件应引用统一设计变量，避免散布无意义的硬编码数值。

> 项目适配：各项取值见第一部分第 3 节。主色是炭黑，强调色是勃艮第红，不设辅助色；语义色里不设成功色和信息色，这两类用中性色加文字。

### 4.2 字体与排版

- 根据产品定位选择字体，不机械使用默认字体。
- 中文项目必须检查中文字体渲染效果。
- 保证标题、正文、辅助文字和数据之间具有清晰层级。
- 数字密集型界面优先考虑等宽数字特性。
- 避免在同一个页面使用过多字体、字重和字号。
- 避免使用低对比度文字作为纯视觉装饰。
- 保证长文本、超长标题、不同语言和动态数据不会破坏布局。

字体资源：

- Google Fonts：https://fonts.google.com/
- Fontsource：https://fontsource.org/
- Geist：https://vercel.com/font
- Inter：https://rsms.me/inter/
- Noto Fonts：https://github.com/notofonts
- LXGW WenKai：https://github.com/lxgw/LxgwWenKai

> 项目适配：中文用系统字体，不随包带中文字体；数字用已随包的 Inter。字阶见第一部分 3.3。

### 4.3 图标系统

优先使用统一图标库：

- Lucide：https://lucide.dev/
- Phosphor Icons：https://phosphoricons.com/
- Tabler Icons：https://tabler.io/icons
- Material Symbols：https://fonts.google.com/icons
- Iconoir：https://iconoir.com/
- Iconify：https://iconify.design/

要求：

- 不使用 Emoji 替代正式功能图标。
- 不混用不同线宽、填充风格和视觉比例的图标。
- 图标尺寸、对齐方式和交互区域保持统一。
- 对于没有明确语义的图标，提供文字说明或 Tooltip。

> 项目适配：两端统一用 Lucide，见第一部分 3.9。

## 5. 视觉设计规范

### 5.1 布局与信息架构

- 优先保证核心任务的完成效率。
- 明确页面的主要操作、次要操作和辅助信息。
- 通过留白、字号、颜色和位置建立视觉层级。
- 使用合理的非对称布局和内容密度。
- 不将所有内容机械地封装为圆角卡片。
- 避免 Card inside Card 的过度嵌套。
- 避免每个区域使用完全相同的视觉权重。
- 不为追求极简而隐藏关键功能。
- Dashboard 应优先展示可操作的信息，而不是装饰性数据。

### 5.2 视觉风格

根据项目需求选择一种主要设计语言，并保持全局一致：

- Minimalism：极简主义。
- Swiss Design：瑞士国际主义设计。
- Editorial Design：编辑式排版。
- Material 3 Expressive：富有表现力的 Android 设计。
- Liquid Glass：液态玻璃与光学折射。
- Glassmorphism：半透明与毛玻璃。
- Spatial UI：空间化界面。
- Bento Grid：模块化信息布局。
- Industrial UI：工业与专业工具界面。
- Functional Modernism：功能主义现代设计。

禁止为了体现设计感而无目的地叠加多种风格。

> 项目适配：选定极简主义一种，参照无印良品微信小程序。

### 5.3 避免 AI 模板化设计

除非业务场景明确需要，否则避免：

- 大面积紫色、蓝色渐变背景。
- 通用 SaaS Hero + Feature Cards 的固定模板。
- 无意义的发光边框。
- 每个组件均使用超大圆角。
- 大量无功能意义的玻璃拟态。
- 过度使用 Bento Grid。
- 大量重复且结构相同的卡片。
- 与内容无关的装饰性粒子动画。
- 没有明确交互价值的悬浮元素。
- 大量无意义的 Badge 和 Pill。
- 用过度留白掩盖信息架构问题。
- 为展示技术能力而牺牲功能效率。

### 5.4 高级视觉效果

允许在适当场景中使用：

- Liquid Glass 与背景折射。
- 实时 Shader。
- Mesh Gradient。
- 动态流体。
- 局部光照与反射。
- 3D Transform。
- Parallax。
- 弹性形变。
- 粒子系统。
- 动态纹理。
- 物理模拟。

实施要求：

- 优先参考 Dinggao、React Bits、Codrops 等成熟实现。
- 每项视觉效果必须服务于明确的产品体验。
- 不影响正文可读性和交互控件识别。
- 不阻塞主要用户操作。
- 控制 GPU、CPU、内存及电池消耗。
- 为低性能设备提供降级方案。
- 不支持相应图形 API 时，应回退到静态效果。

> 项目适配：本项目没有适用场景，这一节的效果都不用（第一部分 2.9）。

## 6. 动画与交互规范

### 6.1 动画原则

动画用于表达：

- 操作反馈。
- 状态变化。
- 页面之间的空间关系。
- 元素之间的关联性。
- 内容层级变化。
- 加载和任务进度。
- 用户手势的物理反馈。

优先使用：

- Spring Animation。
- Shared Element Transition。
- Layout Animation。
- Gesture-driven Animation。
- Morphing Animation。
- Interruptible Animation。
- Predictive Animation。
- Physics-based Animation。

> 项目适配：本项目用到的是操作反馈、状态变化、弹层与抽屉的进出、底部弹层跟手拖动。共享元素过渡和形变动画没有适用场景。

### 6.2 动画时长建议

| 动画类型 | 建议时长 |
|---|---|
| 点击反馈 | 80–150ms |
| Hover 状态 | 100–200ms |
| 开关及微交互 | 150–250ms |
| 组件展开与折叠 | 200–350ms |
| 弹窗出现与消失 | 200–350ms |
| 页面切换 | 250–450ms |
| 复杂共享元素过渡 | 300–500ms |

以上数值作为初始参考，根据元素尺寸、运动距离和实际交互测试进行调整。

> 项目适配：本项目的具体取值见第一部分 3.6，都在上表范围内。

### 6.3 动画性能

- Web 优先使用 transform、opacity 等适合合成层处理的属性。
- Android 优先使用 Compose 原生动画 API。
- 避免不必要的逐帧布局计算。
- 避免大量同时运行的持续性动画。
- 离开视口或进入后台时暂停非必要动画。
- 动画必须允许用户中断或快速反向操作。
- 支持系统减少动态效果的设置。
- 不能因为动画延迟而阻止用户继续操作。
- 以实际设备帧率、卡顿和资源占用作为评估依据。

> 项目适配：安卓用视图系统自带的属性动画，不用 Compose。帧率和资源占用只能在模拟器上看，注明“未经实物验证”。

## 7. Web 实现规范

- 优先沿用项目已有技术栈。
- React 项目优先参考 shadcn/ui、Radix UI、Base UI。
- 使用统一 CSS Variables 或项目既有 Token 系统。
- 优先采用语义化 HTML。
- 支持键盘导航及可见焦点状态。
- 支持鼠标、触摸屏和触控板。
- 实现 Desktop、Tablet、Mobile 响应式布局。
- 禁止仅针对单一截图尺寸开发页面。
- 合理使用 CSS Grid、Flexbox、Container Queries。
- 优先使用 CSS 和轻量动画实现，必要时引入 Motion、GSAP。
- 仅在确有必要时引入 Three.js、WebGL 等重型图形依赖。
- 对图片、字体和非关键组件进行合理延迟加载。
- 避免布局偏移、首屏闪烁和不必要的重渲染。
- 检查不同浏览器的兼容性。
- 遵守 WCAG 2.2 AA 相关无障碍要求。

> 项目适配：技术栈是 Vue 3，令牌放在现有的 `web/src/styles/tokens.css`。三档断点见第一部分 3.7。不引入 Motion、GSAP、Three.js。

## 8. Android 实现规范

- 新建原生项目优先采用 Kotlin 与 Jetpack Compose。
- 优先使用 Material 3 和 Material 3 Expressive 设计体系。
- 对高度定制的组件，可使用 Compose Unstyled。
- 不强制将所有界面设计为默认 Material 风格。
- 不使用 WebView 模拟本可原生实现的主要界面。
- 适配 Edge-to-Edge、WindowInsets 和系统导航区域。
- 支持系统深色模式。
- 支持系统字体缩放。
- 支持 Android 返回手势与 Predictive Back。
- 对平板、折叠屏和不同屏幕尺寸实现自适应布局。
- 根据操作性质提供适当的触觉反馈。
- 保证主要交互区域符合 Android 触控尺寸要求。
- 避免不必要的 Recomposition。
- 长列表使用 LazyColumn、LazyRow 等惰性布局。
- 对复杂视觉效果检查 Android API Level 兼容性。
- Shader、背景模糊、实时折射必须具有兼容性降级方案。
- 使用实际设备或模拟器进行视觉和性能测试。

> 项目适配：
> - 这不是新建项目，保持 XML View，不迁 Compose。
> - 主题从 `Theme.MaterialComponents` 换到 Material 3 主题族，字号走主题的文字样式属性。
> - “避免不必要的 Recomposition”“LazyColumn”对应到视图系统：长列表用 RecyclerView。
> - 深色模式放在浅色版定稿之后做。
> - 平板和折叠屏：布局不写死宽度，在一个宽屏模拟器尺寸上检查不溢出。
> - 开发方没有真机，只在模拟器上测试，注明“未经实物验证”。

## 9. AI Agent 强制执行流程

### Step 1：分析产品

确定：

- 产品类型。
- 目标用户。
- 核心使用场景。
- 主要操作路径。
- 信息密度。
- 设备类型。
- 技术栈。
- 性能及兼容性约束。
- 已有设计系统和品牌要求。

> 项目适配：APP 是磅秤员在秤边单手操作的称重工具，读数要在一臂之外看清；Web 是会计在桌前对账和审核的工具，信息密度高。

### Step 2：检索设计参考

在实现新页面前：

1. 从完整页面设计库寻找至少三个相关参考。
2. 从组件库寻找已有组件实现。
3. 从动画和视觉库寻找适合的动态交互。
4. 比较参考设计的优缺点。
5. 确定适合当前产品的设计方向。
6. 检查源码、许可证及技术兼容性。

如果无法访问外部资源，应明确说明，不得虚构参考内容。

> 项目适配：到本文写成时，这一步还没有做过，只有无印良品小程序的三张截图。每个页面动手前补齐。

### Step 3：制定设计方案

明确：

- 页面信息架构。
- 页面布局。
- 导航方式。
- 视觉风格。
- Design Tokens。
- 基础组件体系。
- 动画策略。
- 响应式布局策略。
- 加载与错误处理策略。
- 无障碍与性能要求。

已有项目优先复用既有设计系统，不得因局部需求擅自重构全局 UI。

> 项目适配：这次是明确要求的全局重构，不属于“擅自重构”。

### Step 4：获取和复用组件

优先级：

1. 项目已有组件。
2. 官方或成熟开源组件。
3. 可直接复用的 Registry 组件。
4. 可获取源码的第三方设计实现。
5. 在现有实现基础上进行定制。
6. 完全自行实现。

通过 MCP、Registry、GitHub、官方文档获取组件时，必须先理解源码、依赖和实现机制。

不得仅凭组件名称推测其实现方式。

### Step 5：开发实现

- 先完成信息架构及主要功能。
- 再建立基础布局和视觉层级。
- 再完善组件状态和交互。
- 最后加入必要的高级视觉效果。
- 保持组件模块化和可复用性。
- 不引入与需求无关的依赖。
- 不修改与当前任务无关的业务逻辑。
- 不为视觉效果破坏已有功能。

> 项目适配：没有“加入高级视觉效果”这一步。

### Step 6：补全界面状态

根据组件及页面性质，实现适用的状态：

- Default。
- Hover。
- Pressed。
- Focused。
- Active。
- Selected。
- Disabled。
- Loading。
- Empty。
- Success。
- Error。
- Offline。
- Permission Denied。
- Partial Data。
- Skeleton。

不得只实现理想数据状态下的静态界面。

> 项目适配：网络断开只做提示，不做离线功能（开发规格 2.4）。加载用简单的加载提示，不强制做骨架屏。

### Step 7：实际渲染与视觉审查

Web：

- 使用浏览器或 Playwright 打开实际页面。
- 获取页面截图。
- 检查 Desktop、Tablet、Mobile 布局。
- 检查交互控件和页面状态。
- 检查浏览器 Console 错误。
- 检查布局溢出与性能。

Android：

- 编译并运行应用。
- 使用 Android Emulator 或 ADB 获取实际截图。
- 检查不同分辨率和字体缩放。
- 检查深色模式。
- 检查手势、导航和动画。
- 检查 Logcat、崩溃、卡顿及渲染异常。

必须根据实际渲染结果进行审查，不得仅通过阅读源码判断视觉质量。

> 项目适配：深色模式的检查放在第二步。

### Step 8：迭代优化

至少检查：

- 视觉层级是否清晰。
- 信息密度是否合理。
- 布局是否存在不必要的空白。
- 字体与图标是否统一。
- 元素对齐是否准确。
- 颜色对比度是否合理。
- 动画是否自然。
- 核心操作是否高效。
- 是否存在模板化设计问题。
- 是否存在不必要的性能开销。

对发现的问题进行修正，并重新渲染验证。

## 10. UI 质量验收标准

按以下维度进行自评：

| 维度 | 权重 |
|---|---:|
| 功能可用性 | 20% |
| 信息架构与布局 | 15% |
| 视觉设计完成度 | 15% |
| 设计系统一致性 | 10% |
| 交互与动画体验 | 10% |
| 性能与资源效率 | 10% |
| 响应式及设备适配 | 10% |
| 无障碍体验 | 5% |
| 代码可维护性 | 5% |

验收要求：

- 建议综合评分达到 90/100。
- 评分必须基于实际检查结果，而非主观推测。
- 核心功能不得存在阻塞性错误。
- 不得存在明显的布局溢出、遮挡和错位。
- 不得存在无法操作的主要控件。
- 不得存在明显的无障碍缺陷。
- 不得因视觉效果造成不可接受的性能损失。
- 不得违反组件及素材的使用许可。
- 未完成的测试必须明确标记。

## 11. Agent 交付要求

完成开发后，提供：

1. 已实现的页面及组件。
2. 实际使用的设计参考及源码链接。
3. 复用组件及其许可证。
4. 关键设计决策。
5. 新增依赖及引入理由。
6. 实际界面截图。
7. 功能和视觉测试结果。
8. 性能及兼容性检查结果。
9. 尚未解决的问题。
10. UI 质量自评及评分依据。

如果执行环境不支持浏览器、模拟器、截图或性能测试，应明确标注未验证项目，不得声称已经通过测试。

## 12. 最终执行原则

- 功能优先于装饰。
- 一致性优先于局部炫技。
- 实际体验优先于静态截图。
- 成熟实现优先于重复造轮子。
- 原生能力优先于不必要的抽象。
- 有目的的动画优先于持续性动画。
- 真实设计参考优先于 AI 默认审美。
- 可维护性优先于短期视觉效果。
- 实际测试优先于主观判断。
- 免费且许可明确的资源优先于商业付费资源。

最终目标不是生成一个看起来由 AI 制作的界面，而是构建具有专业设计质量、成熟交互体验和可靠工程实现的真实产品。

---

# 附：第一部分用到的出处

以下链接都打开核对过。

| 内容 | 出处 |
|---|---|
| 主字号 14、行高 22，一个系统 3 到 5 种字号，字重 400 与 500 | https://ant.design/docs/spec/font-cn |
| 常用字号 22、17、15、14、12 | https://developers.weixin.qq.com/miniprogram/design/ |
| 行首行尾禁则、标点宽度调整、中西文混排 | https://www.w3.org/TR/clreq/ （草案） |
| `text-autospace` | https://developer.mozilla.org/en-US/docs/Web/CSS/text-autospace |
| 设计令牌的通用格式 | https://www.designtokens.org/ |
| Vue 的无样式基础组件 | https://reka-ui.com/ |
| Material 安卓组件库的主题与迁移建议 | https://github.com/material-components/material-components-android/blob/master/docs/getting-started.md |
| 安卓全屏铺满 | https://developer.android.com/develop/ui/views/layout/edge-to-edge |
| 预测性返回 | https://developer.android.com/guide/navigation/custom-back/predictive-back-gesture |
| 触控目标 48dp | https://support.google.com/accessibility/android/answer/7101858 |
| 对比度 4.5:1（数值来自摘要，未逐字读到） | https://www.w3.org/TR/WCAG22/ |
| 状态不只靠颜色表达 | https://carbondesignsystem.com/patterns/status-indicator-pattern/ |
