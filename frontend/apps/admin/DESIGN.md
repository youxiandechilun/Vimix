---
name: Vimix 管理后台
description: 深蓝导航、灰白内容与蓝色操作的传统管理后台
colors:
  primary: "#1668dc"
  primary-hover: "#1253b0"
  primary-light-3: "#5c95e7"
  primary-focus: "#8bb4ee"
  primary-border-soft: "#b9d2f5"
  primary-border-lighter: "#d0e1f8"
  primary-wash: "#e8f0fc"
  primary-active: "#1253b0"
  sidebar: "#001529"
  submenu: "#000f1f"
  nav-hover: "#102a43"
  nav-text: "#c4ced8"
  canvas: "#f0f2f5"
  surface: "#fff"
  text: "#303133"
  text-regular: "#4b4d52"
  text-secondary: "#606266"
  placeholder: "#70747b"
  disabled: "#c0c4cc"
  border: "#dcdfe6"
  divider: "#e4e7ed"
  divider-light: "#ebeef5"
  table-header: "#f5f7fa"
  table-hover: "#f0f6ff"
  table-selected: "#edf4ff"
  success: "#2e7d32"
  warning: "#8c6200"
  danger: "#c03434"
  sidebar-divider: "#193047"
  brand-on-dark-secondary: "#b8c6d4"
  pending-background: "#fff7e6"
  pending-text: "#805900"
  chart-guide: "#909399"
  chart-neutral: "#52647d"
  chart-teal: "#087e8b"
  chart-purple: "#7455b4"
  chart-amber: "#9b6900"
  chart-magenta: "#a34380"
  chart-slate: "#496592"
typography:
  title: { fontSize: "18px", fontWeight: 600, lineHeight: 1.4 }
  body: { fontFamily: '"Microsoft YaHei", "PingFang SC", system-ui, sans-serif', fontSize: "14px", lineHeight: 1.6 }
  label: { fontSize: "13px" }
  mono: { fontFamily: 'Consolas, "SFMono-Regular", monospace', fontSize: "12.5px" }
rounded:
  base: "4px"
spacing:
  compact: "8px"
  control-gap: "10px"
  gap: "12px"
  section: "16px"
  page: "20px"
  brand: "24px"
components:
  button-primary: { backgroundColor: "{colors.primary}", textColor: "{colors.surface}", rounded: "{rounded.base}", padding: "8px 15px", height: "32px" }
  button-primary-hover: { backgroundColor: "{colors.primary-hover}", textColor: "{colors.surface}" }
  button-default: { backgroundColor: "{colors.surface}", textColor: "{colors.text-regular}", rounded: "{rounded.base}", padding: "8px 15px", height: "32px" }
  input: { backgroundColor: "{colors.surface}", textColor: "{colors.text-regular}", rounded: "{rounded.base}", padding: "1px 11px", height: "32px" }
  navigation: { backgroundColor: "{colors.sidebar}", textColor: "{colors.nav-text}", width: "224px" }
  page: { backgroundColor: "{colors.surface}", rounded: "{rounded.base}", padding: "20px" }
  tag: { backgroundColor: "{colors.primary-wash}", textColor: "{colors.primary}", rounded: "{rounded.base}", padding: "0 9px", height: "24px" }
---

# Design System: Vimix 管理后台

## Overview

**Creative North Star: "传统后台"**

本文件是管理端视觉与交互的维护源，记录当前已实现的设计系统。业务范围与规则参考 `E:\Vimix\docs\01_需求\PRD.md`；界面约束参考 `E:\Vimix\frontend\apps\admin\PRODUCT.md`。

界面采用深蓝分级导航、灰色底面、白色内容区和蓝色操作，沿用 Element Plus 的紧凑控件。用户已明确拒绝原绿色风格。

**Key Characteristics:**

- 一级、二级菜单都带图标，当前项清晰可辨。
- 标题、操作、筛选、表格与分页按传统后台顺序组织。
- 页面与表单只做透明度淡入淡出，保留减少动态效果偏好。

## Colors

### Primary

蓝色用于主按钮、链接、当前菜单、输入焦点及键盘焦点；悬停、按下和浅色状态使用前置令牌中的对应变体。

### Neutral

深蓝侧栏与更深的二级菜单区建立导航层次，浅色文字与蓝色选中项保持辨识。内容以灰色底面和白色面板分层，正文、次要文字、占位文字及分隔线使用前置令牌。表头、悬停行与选中行各有固定底色。

成功绿、警告棕黄和危险红仅表达状态或操作语义；成功绿不作为界面主色。

图表以主蓝为首系列，青、紫、棕黄、红、灰蓝、洋红等前置图表色用于区分并列系列，状态图采用固定状态映射，不扩展为页面主题。刷新条件变化而仍保留旧结果时，使用浅黄提示底与深棕文字；深色品牌区域的辅助文字与分隔线使用专属令牌。

## Typography

正文使用前置令牌中的系统中文字体栈。页面标题清晰、克制；辅助信息使用较小字号，标识符使用等宽字体。窄屏（不超过 560px）正文与输入文字增至 16px，页面标题保持标题令牌字号。

## Layout

桌面采用左侧导航（224px）与自适应内容双列，导航占满视口高度并可独立滚动；顶栏最小高度为 56px。所有页面主体在右侧内容区水平居中，最大宽度为 1440px（--vx-page-max-width），两侧自动留白且最少保留页面间距（--vx-page-gap：桌面 20px、中屏 16px、窄屏 12px）。标题区下方分隔，筛选区允许换行，分页统一居中。

不超过 960px 时隐藏桌面侧栏，顶栏最小高度改为 60px，使用从左侧打开的导航抽屉（宽度 `min(300px, 88vw)`），页面外边距为 16px。不超过 560px 时外边距为 12px、内边距为 16px，隐藏面包屑，筛选输入占满可用宽度，分页按导航与跳转分组换行并继续居中。

## Elevation & Depth

内容面板通过底色与细分隔线区分，不添加自定义装饰阴影。输入框保留 Element Plus 的内描边实现；弹层沿用其组件层级和默认阴影。键盘焦点保持可见，通用焦点轮廓为主色实线（2px），偏移为 3px；组件自身焦点样式仍生效。

## Shapes

面板、按钮、输入框与对话框使用统一的小圆角令牌。表格保持直角；不增加大圆角卡片、胶囊导航或装饰性形状。

## Components

- **按钮：** 默认控件高度、内边距与圆角见前置令牌；主按钮采用主色，普通按钮采用白底细边框。请求期间显示处理中状态，避免重复提交。
- **标签：** 沿用 Element Plus 的紧凑状态标签；普通标签采用主色文字与浅色底面，语义状态使用对应状态色。
- **模型管理：** 统一模型配置页使用供应商表格，按名称、协议摘要、URL、Key 配置状态、全部模型数、已启用模型摘要及操作组织列。供应商为主行对象，“模型列表”为首要行操作，编辑其次，删除放末尾并遵守空供应商约束。模型列表使用居中弹窗，默认展示全部类型，提供搜索、类型筛选、分页、能力配置、价格、启停及删除。获取模型和手动添加 ID 直接在同一列表中完成，候选显示“待配置”，不再提供独立“获取模型”大表单；候选只显示 ID 和名称，不推断能力。打开单个能力或价格表单前关闭列表，返回保留其他候选和列表上下文。模型类型使用中文标签及蓝（文字）、紫（图片）、橙（视频）、青（语音转写）四种颜色，不用颜色代替文字。供应商与模型能力表单采用紧凑单列，常用项直接显示，高级参数折叠；容量提供常用值、保留已有自定义值，也可输入真实整数或 K 值。新候选逐个配置并保存为停用模型，价格和启用在列表中单独维护。凭据由供应商统一维护，Key 不回显；多模型可同时启用，由客户端用户选择默认。统一页面额外展示本机 Whisper 只读条目，以“按需启动／未检测”区别云模型状态，不提供不适用的 URL、密钥、云价格、启停或删除。
- **导航：** 一级菜单高 48px，二级菜单高 42px；两级均使用 Element Plus 图标（17px），图标与文字间距为 10px。当前页面所在分组自动展开，允许多个一级分组同时展开；切换页面保留其他分组的展开状态，再次点击标题可手动收起。菜单按权限过滤，权限结果以服务端为准。
- **表格：** 首列为复选框；表头与单元格上下内边距为 10px，长文本允许折行。悬停行与勾选行使用不同浅蓝背景。

- **模型列表密度：** 供应商地址和 Key 状态作为一行辅助信息。获取与低频操作、搜索与类型／状态筛选组成两行紧凑工具栏；默认明确显示“全部类型／全部状态”，无勾选时不占用批量操作行。手动添加仅展开同列表的小输入区，不恢复独立获取表单。模型名称与 ID 相同只显示一次，协议使用中文标签；看图、容量、输入及时长合并为能力列，K 容量保留精确 Token 提示。错误说明提供重试和手动添加，请求标识通过结构化字段放入可展开详情；窄屏错误操作另起一行，不挤窄正文。
- **选择提示：** 显示“已选 N 项”和“清除选择”，计数使用礼貌播报。选择仅属于当前表格；无服务端批量接口时不增加批量动作。
- **删除：** 用户、套餐、积分包与模型的行操作末尾显示红色“删除”，使用共享 DeleteRecordDialog。弹窗水平、垂直居中并淡入淡出；模型使用simple模式，仅显示目标名称与取消／确认删除，不要求原因，不显示大块警告或任务技术说明，其他实体保留原原因表单。提交中禁止重复点击及离开，失败保留弹窗、显示服务端中文说明，成功后清除勾选、刷新并纠正页码。关联限制由服务端判断，不将停用表现为已删除。
- **操作确认：** 遵守 `E:\Vimix\docs\02_开发\UI设计\页面设计规范.md` 的“操作确认”规则，不在页面正文中插入占整行的确认条或确认卡片；必要确认使用居中弹窗。
- **分页：** 共用 AdminPagination，提供每页 10、20、50、100 条选择，使用蓝色当前页、首页、上一页、数字页码、下一页、尾页和“前往 N 页 / 跳转”。整体居中，加载时禁用，修改条数后回到第一页并按所选条数查询或切片；空结果仍保留条数选择。跳转输入拒绝无效及超范围页码；同页点击不重复请求。
- **滚动：** 全局隐藏原生滚动条及 Element Plus 滚动条，页面、导航、宽表、弹窗正文与下拉层仍可通过滚轮、触控板、键盘和程序滚动。
- **表单与对话框：** 沿用 Element Plus 字段与校验反馈，所有查看、编辑弹窗统一水平、垂直居中。字段使用顶部中文标签、38px 控件与统一全宽选择/数字/日期控件；按业务分组，桌面两列、窄屏一列，长字段跨列。内部编号自动生成、历史配置原样保留，枚举与关联配置使用中文选择项。标题、正文、底部操作之间使用分隔线。正文可滚动，最大宽度为 `calc(100vw - 32px)`；编辑失败保留输入，关闭与写操作沿用已有草稿保护和原因确认。
- **查看：** 所有查看入口使用居中 `AdminDialog`，保留 180ms 淡入、120ms 淡出，退出完成后销毁。用户详情最多 860px、窄屏资料单列；订单和使用记录的主要操作查看当前记录本身，保留原列表状态；图表明细最多 680px，用可滚动的文字明细呈现。用户详情写入或填写操作原因期间禁止关闭、切换用户和离开页面。
- **运营导航与表单：** “订单与计费”仅保留订单管理、使用记录，旧的拆分记录入口重定向使用记录。移除任务管理和 Agent 宿主菜单，模型管理只保留“模型配置”一个二级菜单，旧分类、宿主及供应商地址重定向统一模型配置页。验证码规则从登录注册方式中的邮箱/手机号操作进入，共用700px规则弹窗，显示数字验证码预览、位数选择、分钟有效期、重发间隔及错误次数；旧验证码菜单地址重定向登录注册方式。
- **账号区域：** 顶栏右侧以用户图标和 admin 文字显示账号；退出登录位于左侧导航底部，导航内容独立滚动。窄屏退出入口随导航移到抽屉底部。
- **页面与弹层过渡：** 进入 180ms、退出 120ms，仅改变透明度；页面先退出再进入，并暂存高度以减轻内容跳变。查询参数变化不重建页面；对话框在退出动画结束后完成关闭。抽屉和确认框保持淡入淡出，不使用位移或缩放。
- **减少动态效果：** 当 `prefers-reduced-motion: reduce` 生效时，过渡与动画时长缩短至 0.01ms，并取消平滑滚动。
- **首页：** 使用独立一级首页入口及房屋图标，沿用页面淡入淡出。筛选、指标与图表采用白色细边框面板，放在原有灰底上。完整权限下显示六个指标；模型总数和启用数显示在模型图说明中。桌面图表两列，不超过 760px 时一列；不超过 560px 时指标两列。图表提供单位、图例、空态、加载失败重试和文字明细弹窗；图形随容器变化调整尺寸，减少动态效果时关闭图表动画。
- **品牌：** `@vimix/brand/mark.svg` 是客户端和后台共同使用的原绿色 V 标识。侧栏采用白色 Vimix 字样，登录页采用深色字样；图形尺寸通常为 32px，登录页为 44px。浏览器图标引用同一资产。

## Do's and Don'ts

### Do:

- **Do** 复用前置令牌、共享导航、页面过渡、对话框和选择提示，新增管理页面遵循相同结构。
- **Do** 保留中文标签、键盘焦点、导航跳转入口与移动端可用性。
- **Do** 以服务端数据、身份、权限和保存结果呈现状态；刷新失败保留现有内容。

### Don't:

- **Don't** 恢复绿色主色或绿色导航，也不将状态颜色扩展为页面主题。
- **Don't** 增加未接入服务端的批量动作，或把当前表格选择表现为跨页持久选择。
- **Don't** 给页面、表单、抽屉和确认框添加滑动、缩放或其他取代淡入淡出的过渡。
