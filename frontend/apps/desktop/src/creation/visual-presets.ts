import type { CreationAssetKind } from "./types";

/** Bundled examples are presentation assets; they are never project reference assets. */
export interface VisualPreset {
  key: string;
  label: string;
  value: string;
  cover: string;
}

const cover = (key: string): string => `${import.meta.env.BASE_URL}studio/presets/${key}.webp`;

const referenceCover = (name: string): string => `${import.meta.env.BASE_URL}studio/reference-styles/${name}`;

const scriptCover = (key: string): string => `${import.meta.env.BASE_URL}studio/script-styles/${key}.webp`;

/** The image workshop uses the same eight references selected by the user. */
export const IMAGE_STYLE_PRESETS: readonly VisualPreset[] = [
  { key: "cinema", label: "电影质感", value: "电影级画面质感，层次丰富的戏剧光线，精致色彩分级", cover: referenceCover("cinema.jpg") },
  { key: "fantasy", label: "史诗奇幻", value: "奇幻史诗艺术，宏大场景，丰富细节与想象力", cover: referenceCover("fantasy.jpg") },
  { key: "illustration", label: "梦幻插画", value: "梦幻插画艺术，精致奇幻细节，柔和而富有想象力的色彩", cover: referenceCover("illustration.jpg") },
  { key: "chinese", label: "古风国漫", value: "精美古风国漫风格，细腻人物刻画，优雅东方色彩", cover: referenceCover("chinese.jpg") },
  { key: "cyber", label: "赛博朋克", value: "赛博朋克风格，霓虹光线，未来科技氛围，鲜明的冷暖对比", cover: referenceCover("cyber.jpg") },
  { key: "anime3d", label: "3D 动漫", value: "精致三维动漫渲染，细腻材质，柔和环境光与空间层次", cover: referenceCover("anime3d.webp") },
  { key: "portrait", label: "未来人像", value: "未来主义人像，精致人物细节，科技视觉元素，质感光影", cover: referenceCover("portrait.jpg") },
  { key: "concept", label: "概念艺术", value: "电影概念艺术，富有故事感的场景，戏剧光线和丰富质感", cover: referenceCover("concept.jpg") },
];

/** Previous saved values stay selectable without rewriting existing drafts. */
export const LEGACY_SCRIPT_STYLE_PRESETS: readonly VisualPreset[] = [
  { key: "cinema", label: "电影写实", value: "电影写实", cover: cover("cinema") },
  { key: "anime", label: "日系动画", value: "日系动画", cover: cover("anime") },
  { key: "ink", label: "国风水墨", value: "国风水墨", cover: cover("ink") },
  { key: "clay", label: "黏土定格", value: "黏土定格", cover: cover("clay") },
  { key: "product", label: "商业广告", value: "商业广告", cover: cover("product") },
  { key: "documentary", label: "纪录片", value: "纪录片", cover: cover("documentary") },
];

export interface ScriptStylePreset extends VisualPreset { summary: string; look: string; camera: string; avoid: string }
export const CUSTOM_SCRIPT_STYLE_VALUE = "自定义风格";

/** Visual, camera and exclusions recovered from the original workshop's Ur preset definitions. */
export const SCRIPT_STYLE_PRESETS: readonly ScriptStylePreset[] = [
  { key: "modern-realistic", label: "真人现代短剧", value: "真人现代短剧", cover: scriptCover("modern-realistic"), summary: "自然肤质 · 电影光线",
    look: "真人实拍质感，自然肤质、真实衣料与空间比例，克制电影调色", camera: "稳定双人中景与中近景正反打，细微表演，缓推突出情绪", avoid: "卡通脸、塑料皮肤、过度磨皮" },
  { key: "anime-3d", label: "国风3D动漫", value: "国风3D动漫", cover: scriptCover("anime-3d"), summary: "三维角色 · 东方美术",
    look: "国风三维动画，风格化3D角色，精细织物与分层材质，柔和体积光", camera: "有空间层次的三维构图，流畅跟拍与克制环绕，动作保持重量感", avoid: "真人摄影皮肤、二维平涂、廉价游戏贴图" },
  { key: "fantasy-2-5d", label: "日韩2.5D唯美幻想", value: "日韩2.5D唯美幻想", cover: scriptCover("fantasy-2-5d"), summary: "柔光 · 唯美CG",
    look: "日韩2.5D唯美CG，精细角色轮廓，柔和渐变着色，通透色彩与轻盈景深", camera: "柔缓推拉，分层前后景，眼神与光线变化承接情绪", avoid: "粗黑硬线、纪实噪点、写实粗粝皮肤" },
  { key: "republic-film", label: "民国电影质感", value: "民国电影质感", cover: scriptCover("republic-film"), summary: "暖褐色 · 胶片层次",
    look: "民国电影的暖褐胶片色调、窗光明暗层次、细腻布料纹理；服饰时代仍以原剧本为准", camera: "端正构图与门窗框景，沉稳移动，利用前景遮挡表现人物关系", avoid: "擅改剧本年代、霓虹科幻背景、卡通渲染" },
  { key: "period-realistic", label: "古风真人短剧", value: "古风真人短剧", cover: scriptCover("period-realistic"), summary: "古典构图 · 写实材质",
    look: "真人古典影像审美，柔和侧光、织物质感、留白与雅致配色；不擅自改变原作服饰时代", camera: "框景和对称构图，稳镜与缓推，手部和目光细节，空间调度清晰", avoid: "游戏CG脸、夸张特效、替换原作时代" },
  { key: "xianxia", label: "玄幻修仙风格", value: "玄幻修仙风格", cover: scriptCover("xianxia"), summary: "东方幻想 · 立体CG",
    look: "东方玄幻三维CG审美，层叠空间、清透空气感、细腻衣料及冷暖光；仅呈现原剧本已有奇幻元素", camera: "舒展构图，清晰动作路径，景深与机位变化表现空间尺度", avoid: "凭空添加法术或飞行、无依据粒子、廉价游戏截图" },
  { key: "kids-animation", label: "儿童动画风格", value: "儿童动画风格", cover: scriptCover("kids-animation"), summary: "圆润造型 · 明快色彩",
    look: "童趣三维动画，圆润几何造型，明快协调色彩，柔软材质与柔和照明", camera: "易读的中景和完整动作，友好机位高度，表情清晰但不过度变形", avoid: "写实惊悚皮肤、强烈闪烁、脏灰画面" },
  { key: "romance-anime", label: "言情动漫风格", value: "言情动漫风格", cover: scriptCover("romance-anime"), summary: "细腻线条 · 柔和色调",
    look: "言情二维动漫，干净细腻线稿、柔和赛璐璐着色、精致服装线条与柔光", camera: "眼神特写、双人关系构图、轻缓推近与留白，反应镜头服务原剧情", avoid: "真人毛孔、夸张肌肉、美式粗线条" },
  { key: "japanese-anime", label: "日系赛璐璐风", value: "日系赛璐璐风", cover: scriptCover("japanese-anime"), summary: "二维手绘 · 清晰色块",
    look: "日系二维手绘赛璐璐，清晰轮廓、分明色块、手绘背景、统一线条粗细", camera: "明确景别切换、层次构图，关键动作与停顿协调，不靠高速碎剪推进", avoid: "真人摄影、三维塑料材质、全程柔焦" },
  { key: "chinese-mystery", label: "新中式怪谈", value: "新中式怪谈", cover: scriptCover("chinese-mystery"), summary: "低照度 · 中式悬疑",
    look: "新中式悬疑影像，低饱和青灰、克制暗部、局部实景光源和潮湿空气感", camera: "负空间、局部遮挡、缓慢推进、视线与听者反应制造张力", avoid: "无依据鬼怪、擅加惊吓剧情、亮丽卡通色" },
  { key: "daily-vlog", label: "现代日常Vlog", value: "现代日常Vlog", cover: scriptCover("daily-vlog"), summary: "生活自然光 · 轻手持",
    look: "生活纪实影像，自然可用光、真实肤色、日常空间与不过度修饰的材质", camera: "轻微手持呼吸感、眼平机位、自然跟随人物动作，避免无依据戏剧打光", avoid: "大片式过强轮廓光、过度磨皮、动漫比例" },
  { key: "crime-film", label: "现代悬疑电影", value: "现代悬疑电影", cover: scriptCover("crime-film"), summary: "冷调 · 现实张力",
    look: "现实悬疑电影，克制冷调、真实材质、有动机的明暗对比、细腻暗部层次", camera: "过肩与局部特写，稳定轴线，视线和道具信息组织悬念", avoid: "擅加犯罪或暴力事件、鲜艳童趣配色、游戏UI" },
  { key: "western-city", label: "欧美都市风格", value: "欧美都市风格", cover: scriptCover("western-city"), summary: "都市光影 · 电影层次",
    look: "欧美都市电影视觉，成熟冷暖对比、真实建筑空间、细腻胶片纹理；角色身份与地域不变", camera: "都市空间层次构图，利落正反打与动机明确的跟拍，克制自然表演", avoid: "擅改人物族裔与城市、广告式假笑、卡通材质" },
  { key: "chibi", label: "Q版萌系风格", value: "Q版萌系风格", cover: scriptCover("chibi"), summary: "二至三头身 · 软萌色彩",
    look: "Q版萌系二至三头身角色，圆润简化轮廓、柔软色彩，服饰道具保持原作识别特征", camera: "眼平中景、清晰肢体表达、小幅动作与可读反应，避免肢体遮挡", avoid: "写实成人比例、真人毛孔、肢体穿模" },
  { key: "american-comic", label: "硬核美漫风", value: "硬核美漫风", cover: scriptCover("american-comic"), summary: "粗线条 · 高对比色块",
    look: "美式漫画视觉，硬朗轮廓、粗线条、高对比色块、克制网点纹理，不出现文字气泡", camera: "有力斜线构图与明确动作轴线，低机位和近景强调原剧本已有动作", avoid: "新增打斗、对白气泡、日系柔光、真人摄影" },
  { key: "custom", label: "自定义风格", value: CUSTOM_SCRIPT_STYLE_VALUE, cover: scriptCover("custom"), summary: "填写自己的视觉要求",
    look: "严格遵循用户填写的视觉材质、色彩与表现媒介，全片保持统一", camera: "按自定义视觉要求设计构图与运镜，保持空间连续和自然对白节奏", avoid: "无依据混搭、改变剧本事实" },
];

/** Expand a named workshop preset only at prompt compilation; stored legacy and custom values remain untouched. */
export function resolveScriptStylePrompt(value: string, options: { includeCamera?:boolean } = {}): string {
  const preset = SCRIPT_STYLE_PRESETS.find(style => style.value === value && style.key !== "custom");
  return preset ? [preset.label, `视觉材质：${preset.look}`, options.includeCamera===false?"":`构图与运镜：${preset.camera}`, `避免：${preset.avoid}`].filter(Boolean).join("\n") : value;
}

export const CATEGORY_COVERS: Record<CreationAssetKind, string> = {
  character: cover("character"),
  scene: cover("scene"),
  prop: cover("prop"),
};

/** Full character design example; list and category thumbnails retain the portrait cover. */
export const CHARACTER_SHEET_COVER = cover("character-sheet");
