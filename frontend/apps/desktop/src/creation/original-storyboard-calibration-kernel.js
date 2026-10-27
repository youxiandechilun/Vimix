/** Exact pure shared storyboard calibration dependencies from laoma 0.1.219.
 * Original shared SHA256 403be6d6ad5f49f4eedcd1fc3339beefb64476fe4284dcb0da75eb7f1b6925e0; declarations/offsets are in the extraction manifest.
 * No application imports, bootstrap, UI, storage, transport or API credentials.
 */
var mn = "短剧15秒分镜专用";
var pn = "智能导演分镜";
var Ln = "[出镜角色-物品-场景]：";
var _e = (e) => !!e?.startsWith(Ln);
var gn = (e) =>
    !!e?.startsWith(
      Ln +
        `
分镜时长：`,
    );
var lt = (e) => "@" + e.trim().replace(/^@+/, "");
var Fn = (e) =>
    [...new Set(e.filter((t) => t.trim()))].map(lt).join("，") || "无";
function Qr(e) {
  if (!e.structuredPrompt) return e.prompt ?? "";
  if (e.durationSeconds !== 15)
    throw Error(
      "短剧15秒分镜专用固定15秒",
    );
  return Vn(e, !1);
}
function Vn(e, t = !0) {
  let n = e.structuredPrompt;
  if (!n) return e.prompt ?? "";
  if (
    !Number.isFinite(e.durationSeconds) ||
    e.durationSeconds < 1 ||
    e.durationSeconds > 30
  )
    throw Error(
      "智能分镜时长超出支持范围",
    );
  let s = [
    Ln,
    `人物：${Fn(n.characters)}`,
    `场景：${Fn(n.scenes.length ? n.scenes : [e.sceneName])}`,
    `物品：${Fn(n.props)}`,
  ];
  n.voiceBindings.length &&
    s.push(
      "角色-声线绑定：" +
        n.voiceBindings
          .map((i) => `${lt(i.character)}→${i.voice}`)
          .join("；"),
    );
  let r = [
    ...new Set(
      (e.timeline ?? [])
        .filter(
          (i) =>
            i.dialogue?.trim() &&
            i.speaker &&
            !n.characters.includes(i.speaker),
        )
        .map((i) => i.speaker),
    ),
  ];
  (r.length &&
    s.push(
      "画外发声：" +
        r
          .map(
            (i) =>
              `${lt(i)}（仅声音，不出镜）`,
          )
          .join("，"),
    ),
    n.characterLooks?.length &&
      s.push(
        "人物造型：" +
          n.characterLooks
            .map(
              (i) =>
                `${lt(i.character)}使用${lt(i.assetName)}参考图`,
            )
            .join("；"),
      ),
    s.push(
      "",
      "【素材与场景状态】",
      n.sceneState,
    ));
  for (let [i, o] of (e.timeline ?? []).entries())
    (s.push(
      "",
      `｜${t ? "表演段" : "镜头"}${i + 1}｜ ${o.startSeconds}–${o.endSeconds}秒｜${o.shotSize}｜${o.camera}｜`,
      o.action,
    ),
      o.dialogue?.trim() &&
        s.push(
          `【${o.speaker ? lt(o.speaker) : ""}台词】：“${o.dialogue}”`,
        ));
  return (
    s.push(
      "",
      "【表演】",
      n.performance,
      "",
      "【关键锁定】",
      n.continuity,
      "",
      "【视觉风格】",
      n.visualStyle,
      "",
      "全局执行规则：",
      "视频禁止生成字幕、禁止添加水印、禁止出现logo、禁止出现背景音乐；对白按标注人物和顺序说出，听者不代说；动作与物品交接按时间线连续发生，切镜不重复动作、不增加人物。",
    ),
    t &&
      (s.splice(
        1,
        0,
        `分镜时长：${e.durationSeconds}秒`,
      ),
      s.push(
        "表演段仅标注动作与对白的先后时间，不等于切镜。相同机位、景别和视线连续拍摄，不因换说话人自动切换正反打；仅执行明确写出的镜头变化。",
      )),
    s
      .join(
        `
`,
      )
      .trim()
  );
}
var Je = "短剧专用";
var La = "short-drama-15s-v1";
var Ye = "【短剧专用｜15秒】";
var Ci = [
    { start: 0, end: 2, title: "钩子／承接" },
    {
      start: 2,
      end: 5,
      title: "对白推进／进入情绪",
    },
    { start: 5, end: 8, title: "变化／听者反应" },
    { start: 8, end: 12, title: "信息或情绪峰值" },
    {
      start: 12,
      end: 15,
      title: "落点／下一段接口",
    },
  ];
var Mt = (e) => e.trim().replace(/^@+/, "");
var Gn = (e) => [...new Set(e.map(Mt).filter(Boolean))];
var Nt = (e) => (Mt(e) ? `@${Mt(e)}` : "");
var Yr = (e) => Gn(e).map(Nt).join("，") || "无";
function _i(e) {
  if (e.durationSeconds !== 15)
    throw new Error(
      "短剧专用模板固定15秒，请按15秒重新生成分镜；现有内容未修改",
    );
  let t = e.timeline;
  if (!t?.length)
    throw new Error(
      "短剧专用模板需要完整时间轴，不能根据提示词猜测动作与台词顺序",
    );
  let n = 0;
  for (let r of t) {
    if (
      !Number.isFinite(r.startSeconds) ||
      !Number.isFinite(r.endSeconds) ||
      Math.abs(r.startSeconds - n) > 1e-6 ||
      r.endSeconds <= r.startSeconds ||
      r.endSeconds > 15
    )
      throw new Error(
        "短剧专用模板的时间轴必须连续覆盖0到15秒；不会自动改动时间",
      );
    n = r.endSeconds;
  }
  if (Math.abs(n - 15) > 1e-6)
    throw new Error(
      "短剧专用模板的时间轴必须连续覆盖0到15秒；不会自动改动时间",
    );
  if (
    new Set(t.map((r) => r.continuityState?.domain.trim()).filter(Boolean))
      .size > 1
  )
    throw new Error(
      "短剧专用模板只能包含一个连续叙事时空，请将时空变化拆为独立分镜",
    );
  return t;
}
function Ui(e) {
  let t = Gn(e.structuredPrompt.scenes),
    n = Mt(e.sceneName);
  if (t.length > 1 || (!t.length && !n))
    throw new Error(
      "短剧专用模板必须绑定一个场景，请先明确单一场景",
    );
  if (n && t.length && t[0] !== n)
    throw new Error(
      "分镜场景与素材场景不一致，请先核对，不能自动合并场景",
    );
  return t[0] || n;
}
function es(e, t) {
  let n = e.structuredPrompt;
  if (!n) return e.prompt ?? "";
  let s = Ui(e),
    r = _i(e),
    i = new Set(
      Gn([
        ...n.characters,
        ...r.filter((l) => l.dialogue?.trim()).map((l) => l.speaker ?? ""),
      ]),
    ),
    o = n.voiceBindings.filter((l) => i.has(Mt(l.character)) && l.voice.trim()),
    a = r.reduce(
      (l, u) =>
        l + (u.dialogue?.match(/[\p{Script=Han}A-Za-z0-9]/gu)?.length ?? 0),
      0,
    ),
    c = [
      Ye,
      "【参考素材绑定】",
      `人物：${Yr(n.characters)}`,
      `场景：${Nt(s)}`,
      `道具：${Yr(n.props)}`,
      "人物参考用于视觉一致；场景参考用于当前空间环境；道具参考用于本镜物件外观，包括仅使用一次的物件。未提供的参考素材不虚构。",
    ];
  (o.length &&
    c.push(
      "【角色声线绑定】",
      o.map((l) => `${Nt(l.character)}→${l.voice}`).join("；"),
      "以上为已有声线描述，不是已上传样音或固定声纹的证明；实际样音以生成请求为准。",
    ),
    c.push(
      "",
      "【单场景环境与空间锚点】",
      n.sceneState ||
        r[0].continuityState?.start ||
        `全程在${Nt(s)}内拍摄。`,
      "场景内保持已确认的光向、背景、站位、朝向与180度轴线；不插入其他地点、时间或回忆画面。",
      "【视觉风格】",
      n.visualStyle ||
        "真人电影写实，自然光、真实材质、空间比例自然、机位稳定。",
    ),
    n.performance &&
      c.push("【表演核心】", n.performance),
    c.push(
      "【段间衔接】",
      "同场景承接上一镜已成立状态；新场景从本镜0秒直接建立，只继承原剧情明确延续的服装、情绪与随身物件。",
      "本镜的具体动前和结束快照见下方实际时间轴，状态描述不是额外动作，不另演一遍。",
    ),
    n.continuity &&
      n.continuity !== r.at(-1)?.continuityState?.end &&
      c.push(`衔接要求：${n.continuity}`),
    c.push(
      `对白有效字符：${a}（仅统计下方实际台词中的汉字、数字和英文字母；不设最低字数）`,
      "",
      "【五阶段规划】",
      "五阶段只组织叙事关注点，下方实际时间轴的动作顺序与台词触发时刻优先；跨阶段继续同一次表演，不复制台词，不重演动作，不为阶段补造冲突。",
    ));
  for (let l of Ci) {
    let u = r.flatMap((f, m) =>
      f.startSeconds < l.end && f.endSeconds > l.start
        ? [`第${m + 1}段`]
        : [],
    );
    c.push(
      `${l.start}–${l.end}秒｜${l.title}：对应实际时间轴${u.join("、")}的重合区间。`,
    );
  }
  c.push(
    "",
    "【实际时间轴】",
    "只有标明“台词”的正文需要说出；动作、状态、阶段名称与拍摄要求不得念成旁白。说话人切到听者反应时，原声连续，听者闭口。",
  );
  let d = new Map();
  for (let [l, u] of r.entries()) {
    let f = u.continuityState,
      m = u.dialogue,
      p = !!m?.trim();
    (c.push(
      `[${u.startSeconds}–${u.endSeconds}秒] 第${l + 1}段｜${u.shotSize}｜${u.camera}`,
    ),
      f && c.push(`起始快照：${f.start}`));
    let g = () => {
        p &&
          c.push(
            `【${u.speaker ? Nt(u.speaker) : ""}台词】：“${m}”`,
          );
      },
      h = () => {
        let y = u.verifiedSourceAction?.trim()
          ? u.verifiedSourceAction
          : u.action;
        if (!y.trim()) return;
        let S = u.actionContinuation ? d.get(y) : void 0;
        if (S !== void 0) {
          c.push(
            `接续第${S + 1}段的同一动作，仅完成尚未展开的过程，不从头开始、不重演已完成部分。`,
          );
          return;
        }
        let E = u.actionContinuation
          ? f?.changeAt === "end"
            ? p
              ? "接续前段讲话，完整说完本段末片台词后再执行尚未发生的动作一次；已完成动作不重演。"
              : "承接前段既有状态，连续展开本段无对白动作过程，仅执行尚未完成的动作，不重演已完成动作。"
            : "承接前段已开始的同一动作，仅继续尚未完成的过程，不从头开始、不重演已完成部分。"
          : p
            ? f?.changeAt === "start"
              ? "先按原顺序完成本段动作一次，再说本段台词；随后保持结束状态。"
              : f?.changeAt === "end"
                ? "先完整说完本段台词，再按原顺序执行本段动作一次，不得在台词结束前提前执行。"
                : "按本段已保存的动作与对白安排执行，不增加或重演事件。"
            : "从起始快照出发，按原顺序连续展开本段动作一次，到本段结束达到结束快照。";
        (c.push(E, `【动作执行】${y}`), d.set(y, l));
      };
    (f?.changeAt === "none"
      ? (c.push(
          "保持起始位置、姿态与持物关系；不提前执行后段待触发动作，不重演已完成动作。",
        ),
        !u.verifiedSourceAction?.trim() &&
          u.action.trim() &&
          c.push(
            `【${u.actionContinuation ? "持续表演" : "本段表演"}】${u.action}`,
          ),
        u.actionContinuation &&
          c.push(
            "承接前段同一句讲话与既有状态，延续表情和视线，继续本段台词；不重演已完成事件。",
          ),
        g())
      : f?.changeAt === "end" && p
        ? (g(), h())
        : (h(), g()),
      f && c.push(`结束快照：${f.end}`));
  }
  return (
    c.push(
      "",
      "【重要限制】",
      "不新增人物、道具、旁白或背景音乐；不将参考图作为贴纸、人物卡片或画中画叠加。原文明确要求拍摄的手机、相框等实物内容，按原文在真实场景中呈现。",
      n.globalRules || t,
    ),
    c
      .filter((l) => l !== void 0)
      .join(
        `
`,
      )
      .trim()
  );
}
function st(e, t) {
  let n = e.trim();
  if (t.includes(n)) return n;
  if (
    /[（(][^）)]*[）)]\s*$/.test(n) ||
    /(?:介绍|简介|背景|身份|设定|描述|关系|年龄|性别|职业|备注|风格|履历|档案|清单|列表)$/.test(
      n,
    )
  )
    return null;
  let s = n
    .split(/[。！？!?]/)
    .map((r) => r.trim())
    .filter(Boolean);
  if (s.length > 1) {
    let r = st(s.at(-1), t);
    return r !== null ? r : t.some((i) => n.includes(i)) ? "" : null;
  }
  for (let r of [...t].filter(Boolean).sort((i, o) => o.length - i.length)) {
    if (!n.startsWith(r)) continue;
    let i = n.slice(r.length).trim();
    if (
      /^(?:的)?(?:家|住所|住宅|别墅|办公室|公司|急诊室|医院|卧室|客厅|厨房|书房|房间|卧房|楼下|楼上|门口|门前)[^，,。！？]*$/.test(
        i,
      ) ||
      /^(?:的)?(?:电话|手机|声线|声音|语气|照片|服装|外貌|住址|籍贯|身份证|银行卡)$/.test(
        i,
      ) ||
      /^的[^，,。！？]*$/.test(i)
    )
      return null;
    if (/^[和与、]/.test(i) && t.some((o) => o !== r && i.includes(o)))
      return "";
    if (i) return r;
  }
  return /^(?:电话那头|电话另一头|电话里|电话中|听筒里|听筒中|对讲机里|画外音|旁白)(?:[，,\s]|$)/.test(
    n,
  ) ||
    /^(?:他们|她们|他|她|对方|有人)(?:把|将|用|向|对|给|一|直接|突然|缓缓|轻轻|慢慢|拨|接|说|问|答|喊|叫|笑|哭|抬|低|看|望|递|推|拉|转|走|站|坐|拍|叹|深吸|压低|声线|声音|语气)/.test(
      n,
    ) ||
    /^一个声音/.test(n)
    ? ""
    : null;
}
function K(e) {
  if (e === void 0) return;
  if (!e || typeof e != "object" || Array.isArray(e)) return null;
  let t = e,
    n = (c, d, l = !1) => {
      let u = t[c] === void 0 && l ? "" : t[c];
      return typeof u == "string" && u.length <= d && (l || u.trim())
        ? u.trim()
        : null;
    },
    s = n("start", 800),
    r = n("end", 800),
    i = n("domain", 120),
    o = n("evidence", 800, !0);
  if (
    s === null ||
    r === null ||
    i === null ||
    o === null ||
    (t.changeAt !== "start" && t.changeAt !== "end" && t.changeAt !== "none")
  )
    return null;
  let a = (c) =>
    /^(?:同上|同前|保持一致|动作见后文|见后文|见前文)$/.test(
      c.replace(/[\s。.!！]+$/g, ""),
    );
  return a(s) || a(r) || a(i)
    ? null
    : { start: s, end: r, domain: i, evidence: o, changeAt: t.changeAt };
}
var _ = (e) => e.replace(/[@\s]/g, "");
var M = (e) => e.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
function he(e) {
  let t = _(e),
    n = [...new Set(t.match(/现实|闪回|梦境/g) ?? [])];
  if (n.length !== 1) return t;
  let s = n[0],
    r = t.replace(new RegExp(s, "g"), "");
  s === "现实" && (r = r.replace(/当前|现在|此时|此刻|当下|眼下/g, ""));
  let i = r.match(/白天|日间|夜晚|夜间|夜里/g) ?? [],
    o = [
      ...new Set(
        i.map((a) =>
          a === "白天" || a === "日间"
            ? "白天"
            : "夜晚",
        ),
      ),
    ];
  return o.length > 1
    ? t
    : ((r = r
        .replace(/白天|日间|夜晚|夜间|夜里/g, "")
        .replace(/[|/·•，,；;：:]/g, "")),
      JSON.stringify([r, s, o[0] ?? ""]));
}
function ae(e, t) {
  let n = e.sceneName?.trim() || e.structuredPrompt?.scenes?.[0]?.trim() || "";
  return JSON.stringify([n, he(t.domain)]);
}
var gt = () => ({
    postures: new Map(),
    props: new Map(),
    propRegions: new Map(),
    regions: new Map(),
    doors: new Map(),
    containments: new Map(),
  });
var Ue = (e, t) => `${e}\0${t}`;
var ts = (e) =>
    e.anchor === "local"
      ? `门/屋${e.side}`
      : e.side === "内"
        ? `${e.anchor.slice(6)}内`
        : `已离开${e.anchor.slice(6)}`;
var W =
    /如果|假如|倘若|若是|可能|也许|或许|似乎|准备|打算|想要|试图|差点|将要|将会|预计|不详|未知|不确定/;
var is =
    "(?:真正|实际|完全|再次|已经|曾经|再|已|曾)*(?:进|入|出|走|跑|离开|退出|坐|站|起身|跪|躺|拿|拾|捡|端|抱|提|抓|取|接|放|递|交|送|开|关|伸|收|移|转|搬|推|穿|跨|把|将|被)";
var fe = new RegExp(
    `没有|并未|尚未|还未|还没|未曾|未能|不会|不再|不要|不能|不得|并不|不是|不肯|不愿|没(?:有)?|不|未(?=${is})`,
  );
var ce = (e) =>
    e
      .replace(/@/g, "")
      .split(/[，,。；;！？!?\n]/)
      .map((t) => t.replace(/\s/g, ""))
      .filter(Boolean);
var V = (e) =>
    e.replace(/“[^”]*”|「[^」]*」|『[^』]*』|‘[^’]*’|"[^"]*"|'[^']*'/g, "");
var J =
    /转述|复述|引用|描述|提到|回忆|看着|看见|望着|观察|注视|目送|要求|命令|示意|等待|劝|听见|听到|(?:说|说道|喊)[：:]/;
var Ae = {
    坐: "坐下|坐回|落座|坐到[^，。；]{0,12}?(?:椅|沙发|床)",
    站: "起身|站起|站(?:了)?起来",
    跪: "跪下|跪倒",
    躺: "躺下|躺回",
  };
var os = "蹲下|蹲回|俯身|弯腰|躬身";
function ve(e) {
  let t = fe.exec(e);
  return t ? e.slice(0, t.index) : e;
}
function Ee(e) {
  let t = [];
  for (let n of e.split(/[。；;！？!?\n]/))
    for (let s of ce(n)) {
      if (/如果|假如|倘若|若是/.test(s)) break;
      if (!W.test(s)) {
        let r = ve(s);
        r && t.push(r);
      }
    }
  return t;
}
function le(e, t) {
  let n = `^(?:随后|然后|此时|紧接着|闪回中的|现实中的)?${M(t)}`;
  return (
    new RegExp(
      `${n}(?:(?<a>[\一-\鿿])\\k<a>(?<b>[\一-\鿿])\\k<b>地?|[\一-\鿿]{1,4}地)(?:起身|站起|站了起来|坐下|坐回|落座|跪下|躺下|蹲下|走|迈步)`,
    ).test(e) ||
    new RegExp(
      `${n}(?=$|(?:尚未|还未|并未)|未(?=${is})|仍|依|已|正|保持|一直|继续|始终|从|向|把|将|用|一把|踩|咬|灰溜溜|最终|扶|说|讲|连续|缓|慢|轻|随|立|先|再|后|最后|本句|这一句|双手|左手|右手|手|起|站|坐|跪|躺|蹲|弯腰|躬身|落|拿|拾|捡|端|抱|提|抓|取|接|放|转|伸|抬|走|迈步|侧身|俯身|突然|猛|急|踉跄|痛苦|挣扎|忍|吃力|兴奋|激动|紧张|无奈|迅速|麻利|顺势|动作|在|位于|进|入|出|离开|退出|穿过|跨过|被带|被送|被移|被搬|移动|转移|改变位置|换了位置)`,
    ).test(e)
  );
}
function Le(e, t) {
  let n = V(e),
    s = [];
  for (let r of n.split(/[。；;！？!?\n]/)) {
    let i = ce(r),
      o;
    for (let a of i) {
      if (/如果|假如|倘若|若是/.test(a)) break;
      if (W.test(a)) {
        o = void 0;
        continue;
      }
      if (J.test(a) || /他|她|对方|别人|有人|听者/.test(a)) {
        o = void 0;
        continue;
      }
      let c = ve(a),
        d = t.filter((l) => le(a, l));
      if (d.length === 1) {
        ((o = d[0]), c && s.push(c));
        continue;
      }
      if (d.length > 1) {
        o = void 0;
        continue;
      }
      if (t.some((l) => a.includes(l))) {
        (/^(?:目光|视线|眼神)[^，。；]{0,12}?(?:看向|望向|朝向|转向|落在|落向|回到)/.test(
          a,
        ) || (o = void 0),
          c && s.push(c));
        continue;
      }
      c && s.push(o ? o + c : c);
    }
  }
  return s;
}
var Wn =
    "(?:(?:[\一-\鿿]{1,4}色|陶瓷|瓷质|纸质|木质|金属|玻璃|塑料)(?:的)?){0,2}";
var te = (e) => Wn + M(e);
var as = (e) => e.replace(/^(桌|茶几|柜|椅|床|地)(?:子)?(?:面|上)$/, "$1上");
function se(e, t) {
  let n = M(t);
  return new RegExp(
    `(?:[两二三四五六七八九十几多数]|\\d{1,3})(?:个|只|件|枚|把|套|根|支|本|张|瓶|杯|扇|道)?${Wn}${n}|(?:另[一两]|另一|各自(?:的)?|各人(?:的)?|每[人个只件])(?:只|个|件|枚|把|套|根|支|本|张|瓶|杯|扇|道)?${Wn}${n}`,
  ).test(_(e));
}
function ge(e, t, n, s) {
  t.has(n) ||
    (e.has(n) && JSON.stringify(e.get(n)) !== JSON.stringify(s)
      ? (e.delete(n), t.add(n))
      : e.set(n, s));
}
function Bt(e, t, n) {
  let s = new Map(),
    r = new Set(),
    i = _(n),
    o = tr(e, t, n);
  for (let a of t) {
    let c = (l, u) => s.set(Ue(a, l), { actor: a, anchor: l, side: u }),
      d = (l) => {
        if (o.some((f) => f.actor === a) || !re(e, a, l, t)) return !1;
        let u =
          e.match(
            new RegExp(`${M(a)}([^，。；]{0,28}?)(?:${l})`),
          )?.[1] ?? "";
        return !/说(?:要|会)|(?:表示|声称|承诺|答应)(?:自己)?(?:要|会)|希望|想/.test(
          u,
        );
      };
    for (let [l, u] of [
      ["内", "(?:进|入)"],
      [
        "外",
        "(?:走出|跑出|退出|出|离开)",
      ],
    ]) {
      let f = `${u}(?:了)?(?:房门|门|屋|房间|室)(?:内|里|外)?(?=$|后|并|且|继续|随后|然后)`;
      (d(f) && (c("local", l), r.add(a)),
        i &&
          d(
            `${u}(?:了)?${M(i)}(?:内|里|中|外)?(?=$|后|并|且|继续|随后|然后)`,
          ) &&
          (c(`scene:${i}`, l), r.add(a)));
    }
    (i &&
      d("(?:已经|已)?离开(?:了)?(?:后)?$") &&
      (c(`scene:${i}`, "外"), r.add(a)),
      d(
        "(?:进|入|走出|跑出|退出|离开)(?:了)?[\一-\鿿]{0,16}(?:厅|室|屋|房间|房门|门|楼道|院子|庭院)(?:内|外|里)?(?=$|后|并|且|继续|随后|然后)",
      ) && r.add(a),
      d(
        "(?:被(?:带|送|移|搬)(?:到|往)|移动到|转移到)(?:别处|另一处|其他地方)|(?:改变|换了)位置|(?:穿过|跨过)另一扇门",
      ) && r.add(a));
  }
  for (let a of o) {
    r.add(a.actor);
    for (let c of a.passenger ? [a.passenger] : [])
      (s.set(Ue(c, a.anchor), { actor: c, anchor: a.anchor, side: a.side }),
        r.add(c));
  }
  return { targets: s, movers: r };
}
function tr(e, t, n, s = []) {
  if (W.test(e) || fe.test(e) || J.test(e) || /[“”「」『』"]/.test(e))
    return [];
  let r = [],
    i = _(n);
  for (let o of t) {
    let a = e.match(
      new RegExp(
        `^${M(o)}(?:已经|已|直接|先|随即|立即|随后|然后)*(?:扶(?:着|住)?|带(?:着)?|领(?:着)?)([^，。；]{1,20}?)(进入|走进|进|入|走出|离开)(房门|房间|门|屋|室${i ? "|" + M(i) : ""})(?:内|里|中|外)?(?=$|并|且|后|继续|随后|然后)`,
      ),
    );
    if (!a || /让|要求|命令|示意|希望|说|想|会|要/.test(a[1])) continue;
    let c = a[1].replace(/^(?:自己的|自己)/, ""),
      d = [
        ...new Set(
          s
            .filter(
              (f) =>
                f.actor === o &&
                f.role === c &&
                t.includes(f.character) &&
                f.character !== o,
            )
            .map((f) => f.character),
        ),
      ],
      l = t.includes(a[1]) ? a[1] : d.length === 1 ? d[0] : void 0,
      u = a[3] === i ? `scene:${i}` : "local";
    r.push({
      actor: o,
      passenger: l,
      anchor: u,
      side:
        a[2] === "走出" || a[2] === "离开"
          ? "外"
          : "内",
    });
  }
  return r;
}
function Fi(e, t, n) {
  let s = new Map(),
    r = new Set(),
    i = _(n);
  for (let o of Fe(e)) {
    for (let [a, c] of Bt(o, t, n).targets) ge(s, r, a, c);
    for (let a of t) {
      let c = `^(?:随后|然后|此时|紧接着)?${M(a)}(?:仍然|依然|已经|保持|仍|正|已|一直|继续|始终)?`,
        d =
          "(?:(?:站|坐|跪|躺)(?:着)?(?:在|于)|在|位于)",
        l = o.match(
          new RegExp(
            `${c}(?:${d})?(?:房门|门|屋|房间|室)(内|外|里)(?=$|[的旁边前后身]|近门|仍|并|且|继续)`,
          ),
        );
      (l &&
        ge(s, r, Ue(a, "local"), {
          actor: a,
          anchor: "local",
          side: l[1] === "外" ? "外" : "内",
        }),
        i &&
          new RegExp(
            `${c}(?:${d})?${M(i)}(?:内|里|中)(?=$|[的旁边前后身]|仍|并|且|继续|面向|说|讲)`,
          ).test(o) &&
          ge(s, r, Ue(a, `scene:${i}`), {
            actor: a,
            anchor: `scene:${i}`,
            side: "内",
          }));
    }
  }
  return s;
}
function xn(e, t) {
  return t.some((n) =>
    new RegExp(
      `^${M(n)}(?:说(?:道)?|声称|表示|喊(?:道)?)(?!完|着|话)`,
    ).test(e),
  );
}
function En(e, t, n = []) {
  let s = new Map(),
    r = new Set(),
    i = t.filter((d) => /门$/.test(d));
  if (i.length > 1 || se(e, "门")) return s;
  let o = i.length
      ? `(?:${M(i[0])}|房门|门扇|门)`
      : "(?:房门|门扇|门)",
    a = i.length
      ? o
      : "(?:入户门|正门|侧门|后门|大门|木门|铁门|玻璃门|房门|门扇|门)",
    c = n.length
      ? new RegExp(
          `^(?:${n.map(M).join("|")})(?:把|将)${a}(?:先)?(?:回带|带拢)(?:到|至)(?:半开|半掩)(?:再|然后|随后)(?:(?:向外|向内|向楼道方向|向室内方向))?(?:拉开|推开)(?:到|至)(?:全开|敞开)$`,
        )
      : void 0;
  for (let d of Ee(V(e))) {
    if (J.test(d) || xn(d, n) || /镜头|画面|屏幕|照片|图案/.test(d)) continue;
    if (c?.test(d)) {
      ge(s, r, "local", "full");
      continue;
    }
    let l = d.match(
      new RegExp(
        `(全开|敞开|半开|半掩|关闭|紧闭|关着)的${a}`,
      ),
    );
    l &&
      ge(
        s,
        r,
        "local",
        /全开|敞开/.test(l[1])
          ? "full"
          : /半开|半掩/.test(l[1])
            ? "partial"
            : "closed",
      );
    let u = d.match(
      new RegExp(
        `${o}(?:仍然|依然|已经|仍|已|刚|只|仅|保持)*(?:(?:在|于)(?:远处|近处|原处|原位|门口|旁边))?(?:是|处于)?(.+)$`,
      ),
    );
    if (!u) continue;
    let f = u[1],
      m =
        /(?:没有|并未|尚未|还未|还没|没|未)(?:完全|全|真正|实际)?(?:敞开|大开|全开|打开|拉开|开启|关闭|关上|闭合|关着|合上)/.exec(
          f,
        ),
      p = m ? f.slice(0, m.index) : f,
      g =
        /(?:开|拉开|开启)(?:了)?(?:一条|一道|一个|窄)?缝|(?:只|仅)?开(?:了)?一条缝|半开|半掩|开到一半/.test(
          p,
        )
          ? "partial"
          : /敞开|全开|完全(?:打开|拉开|开启)|大开/.test(p)
            ? "full"
            : /^(?:仍然|仍|保持)?(?:关闭|关着|紧闭|闭合|关上|合上)/.test(p)
              ? "closed"
              : void 0;
    g && ge(s, r, "local", g);
  }
  return s;
}
function Hn(e, t, n) {
  let s = t.filter((i) => i.endsWith("门"));
  if (s.length > 1 || se(e, "门")) return !1;
  let r = s.length
    ? `(?:${M(s[0])}|房门|门扇|门)`
    : "(?:入户门|公寓门|房门|门扇|门)";
  return Ee(V(e)).some(
    (i) =>
      !J.test(i) &&
      !xn(i, n) &&
      !/镜头|画面|屏幕|照片|图案|卧室门|厨房门|卫生间门|阳台门|侧门|后门/.test(
        i,
      ) &&
      new RegExp(
        `(?:${r}(?:仍然|依然|已经|仍|已|刚|保持)*(?:是|处于)?(?:打开|开着|开启|敞开|全开|半开|半掩)|(?:打开|开着|敞开|全开|半开|半掩)的${r})`,
      ).test(i),
  );
}
function cs(e, t, n, s = []) {
  let r = new Map(),
    i = new Set(),
    o = t.filter(
      (a) => /(?:盒子?|箱子?|包|袋|口袋|抽屉)$/.test(a) && !n.has(a),
    );
  for (let a of t)
    if (!(n.has(a) || se(e, a)))
      for (let c of o.filter((d) => d !== a && !se(e, d))) {
        let l = (/(?:盒子?|箱子?)$/.test(c) ? it(c, o, e) : [c])
          .map(M)
          .sort((u, f) => f.length - u.length)
          .join("|");
        if (l)
          for (let u of Ee(V(e))) {
            if (
              J.test(u) ||
              xn(u, s) ||
              /镜头|画面|照片|图案|印有|部分|一角|半张|用于|用来|用途|可(?:以)?装|能装/.test(
                u,
              )
            )
              continue;
            let f = te(a),
              m =
                zn(u, a, l) ||
                new RegExp(
                  `(?:${l})(?:的)?(?:里面|内|里|中)(?:的)?${f}(?=$|[；，。]|仍|并|且)`,
                ).test(u) ||
                new RegExp(
                  `(?:${l})(?:仍然|依然|已经|仍|已)?(?:装有|装着)${f}(?=$|并|且|的|仍)|(?:装有|装着)${f}的(?:${l})(?=$|并|且|仍|上|里|中)`,
                ).test(u),
              p = new RegExp(
                `${f}(?:仍然|依然|已经|仍|已)?(?:在|位于|放在)(?:${l})(?:的)?(?:外面|外)(?=$|并|且|仍)`,
              ).test(u);
            (m || p) &&
              ge(r, i, a, { container: c, side: m ? "inside" : "outside" });
          }
      }
  return r;
}
function nr(e, t, n, s) {
  let r = new Map(),
    i = Fe(e);
  for (let a of i)
    if (
      !t.some((d) =>
        re(
          a,
          d,
          "放回|放入|放进|塞入|塞进|取出|拿出|抽出|放在|放到",
          t,
        ),
      )
    )
      for (let [d, l] of cs(a, n, s, t)) r.set(d, l);
  let o = n.filter(
    (a) => /(?:盒子?|箱子?|包|袋|口袋|抽屉)$/.test(a) && !s.has(a),
  );
  for (let a of n.filter((c) => !s.has(c)))
    for (let c of o.filter((d) => d !== a)) {
      let l = (/(?:盒子?|箱子?)$/.test(c) ? it(c, o, e) : [c]).map(M).join("|"),
        u = te(a);
      if (!l) continue;
      let f = i.some((g) =>
          t.some((h) =>
            re(
              g,
              h,
              `从(?:${l})(?:的)?(?:里面|内|里|中)(?:取出|拿出|抽出)(?:了)?${u}|${u}从(?:${l})(?:的)?(?:里面|内|里|中)(?:取出|拿出|抽出)`,
              t,
            ),
          ),
        ),
        m = i.findIndex((g) =>
          new RegExp(
            `(?:打开|揭开)(?:那个|那只|这个|这只)?(?:${l})(?=$|的|并|且)`,
          ).test(g),
        ),
        p =
          m >= 0 &&
          i
            .slice(m + 1)
            .some((g) =>
              new RegExp(
                `^(?:${t.map(M).join("|")}|她|他)?(?:露出|显露出)(?:那|这)?(?:张|个|件|只|枚)?${u}(?=$|并|且)`,
              ).test(g),
            );
      (f || p) && r.set(a, { container: c, side: "inside" });
    }
  return r;
}
function Li(e, t, n) {
  let s = new Map(),
    r = t.filter(
      (i) => /(?:盒子?|箱子?|包|袋|口袋|抽屉)$/.test(i) && !n.has(i),
    );
  for (let i of t.filter((o) => !n.has(o)))
    for (let o of r.filter((a) => a !== i)) {
      let c = (/(?:盒子?|箱子?)$/.test(o) ? it(o, r, e) : [o]).map(M).join("|");
      if (c)
        for (let d of Fe(e))
          /说(?:要|会)|表示(?:要|会)|声称|承诺|答应|希望|想要|打算|准备|要求|命令|示意|劝/.test(
            d,
          ) ||
            (new RegExp(
              `(?:把|将)${te(i)}(?:重新|再|轻轻|缓缓|慢慢)*(?:放回|放入|放进|塞入|塞进)(?:${c})(?:里面|内|里|中)?(?=$|后|并|且)`,
            ).test(d)
              ? s.set(i, { container: o, side: "inside" })
              : new RegExp(
                  `从(?:${c})(?:的)?(?:里面|内|里|中)(?:取出|拿出|抽出)(?:了)?${te(i)}|${te(i)}从(?:${c})(?:的)?(?:里面|内|里|中)(?:取出|拿出|抽出)`,
                ).test(d) && s.set(i, { container: o, side: "outside" }));
    }
  return s;
}
function ds(e, t = "") {
  let n = [
    "(?:家|屋|房间|门|桌|茶几|柜|沙发|椅|床)(?:中|内|外|里|边|旁|前|后|上|下)",
    "室内",
    "室外",
  ];
  t && n.push(`${M(_(t))}(?:中|内|外|里|边|旁)?`);
  let s =
    "(?:仍然|依然|已经|保持|仍|正|已|一直|继续|始终)*";
  return `^${M(e)}${s}(?:在|位于)(?:${n.join("|")})${s}(坐着|坐在|坐姿|站着|站在|站立|站姿|跪着|跪在|跪姿|躺着|躺在|躺姿)`;
}
function Vi(e, t, n, s = "") {
  let r = V(e),
    i = Le(r, t),
    o = new RegExp(
      `${W.source}|${J.source}|他|她|对方|别人|有人|听者`,
    ),
    a = [...new Set(t)]
      .sort((f, m) => m.length - f.length)
      .map(M)
      .join("|"),
    c = `(?:${a})(?:[和与及、](?:${a})){1,2}`,
    d =
      "(?:仍然|依然|已经|保持|仍|正|已|一直|继续|始终)*",
    l =
      "(坐着|坐在|坐姿|站着|站在|站立|站姿)",
    u = a
      ? new RegExp(
          `${c}(?:都|均|一同|一起)?(?:原本|本来|原)?${d}${l}`,
        )
      : void 0;
  for (let f of r.split(/[。；;！？!?\n]/))
    for (let m of ce(f)) {
      if (/如果|假如|倘若|若是/.test(m)) break;
      if (
        !W.test(m) &&
        !fe.test(m) &&
        !o.test(m) &&
        !/看向|望向|说|讲|问|分别|各自|一个|一人|照片|画面|镜头/.test(m)
      ) {
        let h = n === "start" ? "(?:原本|本来|原)?" : "",
          y =
            a &&
            m.match(
              new RegExp(
                `^(?:随后|然后|此时|紧接着)?(${c})(?:都|均|一同|一起)?${h}${d}${l}`,
              ),
            );
        if (y && !/坐|站|跪|躺|起身/.test(m.slice(y[0].length))) {
          let S = [],
            E = y[1];
          for (; E; ) {
            let w = E.match(
              new RegExp(`^(${a})(?=[和与及、]|$)`),
            );
            (S.push(w[1]), (E = E.slice(w[1].length)), E && (E = E.slice(1)));
          }
          if (new Set(S).size === S.length)
            for (let w of S) i.push(w + y[2][0] + "着");
        }
      }
      let p = o.exec(m);
      if (!p || p.index === 0) continue;
      let g = ve(m.slice(0, p.index));
      for (let h of t) {
        let y = `^(?:随后|然后|此时|紧接着)?${M(h)}(?:的)?(?:左手|右手|双手|手中|手里)?(?:仍然|依然|已经|保持|仍|正|已|一直|继续|始终)*`,
          S =
            "(?:坐着|坐在|坐姿|站着|站在|站立|站姿|跪着|跪在|跪姿|躺着|躺在|躺姿|拿着|持着|握着|端着|抱着|提着|手持|手握)",
          E =
            n === "start" &&
            new RegExp(`^${M(h)}(?:原本|本来|原)${S}`).test(
              g,
            );
        (new RegExp(y + S).test(g) || new RegExp(ds(h, s)).test(g) || E) &&
          i.push(g);
      }
    }
  return [...new Set(i)].filter((f) => !u?.test(f));
}
var Ze = new Map();
function ns(e) {
  return {
    postures: new Map(e.postures),
    doors: new Map(e.doors),
    propRegions: new Map(e.propRegions),
    props: new Map([...e.props].map(([t, n]) => [t, { ...n }])),
    regions: new Map([...e.regions].map(([t, n]) => [t, { ...n }])),
    containments: new Map([...e.containments].map(([t, n]) => [t, { ...n }])),
  };
}
function oe(e, t, n, s, r = "", i, o) {
  let a = JSON.stringify([e, t, n, [...s], r, i ?? null, [...(o ?? [])]]),
    c = Ze.get(a);
  if (c) return (Ze.delete(a), Ze.set(a, c), ns(c));
  let d = ji(e, t, n, s, r, i, o);
  return (
    a.length <= 16384 &&
      (Ze.size >= 512 && Ze.delete(Ze.keys().next().value), Ze.set(a, ns(d))),
    d
  );
}
function Bi(e, t, n) {
  let s = [];
  for (let r of _(V(e)).split(/[。；;！？!?\n]/)) {
    let i = t.filter((c) => r.includes(c));
    if (i.length !== 1 || J.test(r) || W.test(r) || fe.test(r)) continue;
    let o = r.split(/[，,]/),
      a = i[0];
    if (
      !(
        o.length < 2 ||
        !le(o[0], a) ||
        /说|讲|问|答|喊|认为|觉得|想/.test(o[0].slice(a.length))
      )
    )
      for (let c of o.slice(1))
        for (let d of n) {
          let l = c.match(
            new RegExp(
              `^${te(d)}(?:仍然|依然|已经|仍|已)?(?:在|位于)(?:她|他|其)(?:的)?(左手|右手|双手|手中|手里|手上|怀里)(?:中|里|上)?$`,
            ),
          );
          l && s.push(`${d}在${a}${l[1]}`);
        }
  }
  return s;
}
function ji(e, t, n, s, r = "", i, o) {
  let a = gt();
  ((a.regions = Fi(e, t, r)),
    (a.doors = En(e, n, t)),
    (a.containments = cs(e, n, s, t)));
  let c = new Set(),
    d = new Set(s),
    l = [...Vi(e, t, i, r), ...Bi(e, t, n)];
  for (let m of l)
    for (let p of t)
      for (let [g, h] of Object.entries(Ae))
        re(m, p, h, t) && ge(a.postures, c, p, g);
  for (let m of l.filter((p) => !J.test(p))) {
    for (let p of t) {
      let g = M(p),
        h =
          m.match(
            new RegExp(
              `${g}(?:仍然|依然|已经|保持|仍|正|已|一直|继续|始终)?(坐着|坐在|坐姿|站着|站在|站立|站姿|跪着|跪在|跪姿|躺着|躺在|躺姿)`,
            ),
          ) ??
          m.match(new RegExp(ds(p, r))) ??
          (i === "start"
            ? m.match(
                new RegExp(
                  `^${g}(?:原本|本来|原)(坐着|坐在|坐姿|站着|站在|站立|站姿|跪着|跪在|跪姿|躺着|躺在|躺姿)`,
                ),
              )
            : null);
      h && ge(a.postures, c, p, h[1][0]);
      for (let y of n) {
        if (d.has(y)) continue;
        let S = te(y),
          E =
            "(?:仍然|依然|已经|仍|正|已|一直|继续|始终|随后|然后|先|再|此时|紧接着|依旧)*",
          w =
            new RegExp(
              `${g}(?:的)?(?:左手|右手|双手|手中|手里)?${E}(?:拿着|持着|握着|端着|抱着|提着|手持|手握)${S}(?:样品)?(?![\\p{L}\\p{N}])`,
              "u",
            ).test(m) ||
            new RegExp(
              `${S}(?:仍然|依然|仍|已)?(?:在|位于)${g}(?:的)?(?:左手|右手|双手|手中|手里|手上|怀里)`,
            ).test(m) ||
            new RegExp(
              `${S}(?:仍然|依然|已经|仍|已)?由${g}(?:的)?(?:左手|右手|双手)?${E}(?:拿着|持着|握着|端着|抱着|提着)`,
            ).test(m) ||
            new RegExp(
              `^${g}${E}(?:把|将)${S}(?:紧紧)?(?:搂|抱)在(?:自己)?怀里$`,
            ).test(m),
          b = new RegExp(
            `${g}(?:的)?(?:左手|右手|双手)?${E}(?:拿着|持着|握着|端着|抱着|提着|手持|手握)${S}(?=说|讲话|继续|回应|回答|看|听|站|坐|$)`,
          ).test(m);
        (w || b) && ge(a.props, d, y, { kind: "holder", value: p });
      }
    }
    for (let p of n) {
      if (d.has(p)) continue;
      new RegExp(
        `${te(p)}(?:仍然|依然|已经|仍|已)?(?:被)?(?:(?:拿|握|持|端|抱|提)(?:着)?在|在|位于)(?:手中|手里|手上|怀里)$`,
      ).test(m) &&
        a.props.get(p)?.kind !== "holder" &&
        ge(a.props, d, p, { kind: "holder", value: "" });
      let h =
          "(?:门(?:口)?(?:内|外)|(?:桌|茶几|柜|沙发|椅|床|地|门)[^，。；]{0,3}?(?:上|下|边|旁|前|后|里|内|面))",
        y =
          m.match(
            new RegExp(
              `${te(p)}(?:仍然|依然|已经|仍|已)?(?:放在|摆在|搁在|位于|在)(${h})(?=说|讲话|继续|回应|回答|$)`,
            ),
          ) ??
          m.match(
            new RegExp(
              `^(${h})(?:仍然|依然|已经|仍|已)?(?:放着|摆着|搁着|放有|摆有|有)${te(p)}(?=$|并|且|仍)`,
            ),
          ),
        S = t.length ? `(?:(?:${t.map(M).join("|")})(?:的)?)?` : "",
        E = m.match(
          new RegExp(
            `^${S}(?:面前|身旁|旁边|近旁)?(${h})(?:仍然|依然|已经|仍|已)?(?:放着|摆着|搁着|放有|摆有|有)(.+)$`,
          ),
        ),
        b = E?.[2]
          .split(/与|和|及|、/)
          ?.some((I) => new RegExp(`^${te(p)}(?:样品)?$`).test(I))
          ? E
          : null,
        $ = y ?? b;
      if ($) {
        let I = $[1].match(/^门(?:口)?(内|外)$/)?.[1];
        I
          ? ge(a.propRegions, d, p, I)
          : ge(a.props, d, p, { kind: "location", value: as($[1]) });
      }
    }
  }
  let u = new Map([...(o ?? []), ...a.regions]),
    f = (m) => {
      if (
        u.get(Ue(m, `scene:${_(r)}`))?.side === "内" &&
        /(?:厅|室|屋|房间|厨房)$/.test(_(r))
      )
        return "门内";
      let g = u.get(Ue(m, "local"));
      return g ? `门${g.side}` : void 0;
    };
  for (let m of V(e).split(/[。；;！？!?\n]/)) {
    let p;
    for (let g of ce(m)) {
      if (/如果|假如|倘若|若是/.test(g)) break;
      if (W.test(g) || fe.test(g) || J.test(g) || /镜头|画面|屏幕/.test(g)) {
        p = void 0;
        continue;
      }
      let h = t.filter(
        (y) =>
          le(g, y) ||
          new RegExp(
            `^${M(y)}(?=神情|情绪|穿着|(?:的)?脚边)`,
          ).test(g),
      );
      h.length === 1
        ? (p = h[0])
        : t.some((y) => g.includes(y)) && (p = void 0);
      for (let y of n) {
        if (d.has(y)) continue;
        let S = t.filter((b) =>
            new RegExp(
              `${te(y)}(?:仍然|依然|仍)?(?:放在|位于|在)${M(b)}(?:的)?脚边(?=$|并|且|仍)`,
            ).test(g),
          ),
          E =
            S.length === 1
              ? S[0]
              : p &&
                  new RegExp(
                    `(?:^${M(p)}(?:的)?|^)脚边(?:仍然|依然|仍)?(?:放着|摆着|放有|有)${te(y)}(?=$|并|且|仍)`,
                  ).test(g)
                ? p
                : void 0,
          w = E && f(E);
        w && ge(a.propRegions, d, y, w.slice(-1));
      }
    }
  }
  return a;
}
function Ot(e, t) {
  let n = [];
  for (let [s, r] of e.doors) {
    let i = t.doors.get(s);
    i &&
      r !== i &&
      n.push({
        label: "门开启程度",
        before: r,
        after: i,
        door: { anchor: s, from: r, to: i },
      });
  }
  for (let [s, r] of e.containments) {
    let i = t.containments.get(s);
    if (i && (r.container !== i.container || r.side !== i.side))
      n.push({
        label: `${s}容器关系`,
        prop: s,
        before: `${r.container}${r.side === "inside" ? "内" : "外"}`,
        after: `${i.container}${i.side === "inside" ? "内" : "外"}`,
        containment: { from: r, to: i },
      });
    else if (
      !i &&
      r.side === "inside" &&
      t.props.get(s)?.kind === "holder" &&
      e.props.get(s)?.kind !== "holder"
    ) {
      let o = t.props.get(s);
      n.push({
        label: `${s}容器关系`,
        prop: s,
        before: `${r.container}内`,
        after: `${o.value || "有人"}手持`,
        containment: { from: r },
        toProp: o,
      });
    }
  }
  for (let [s, r] of e.propRegions) {
    let i = t.propRegions.get(s);
    i &&
      r !== i &&
      n.push({
        label: `${s}世界位置`,
        prop: s,
        before: `门${r}`,
        after: `门${i}`,
        propRegion: { from: r, to: i },
      });
  }
  for (let [s, r] of e.regions) {
    let i = t.regions.get(s);
    i &&
      r.side !== i.side &&
      n.push({
        label: `${r.actor}${r.anchor === "local" ? "世界区域" : "在场状态"}`,
        actor: r.actor,
        before: ts(r),
        after: ts(i),
        region: { from: r, to: i },
      });
  }
  for (let [s, r] of e.postures) {
    let i = t.postures.get(s);
    i &&
      r !== i &&
      n.push({ label: `${s}姿态`, actor: s, before: r, after: i });
  }
  for (let [s, r] of e.props) {
    let i = t.props.get(s);
    i &&
      (r.kind !== i.kind ||
        ((r.kind === "location" ||
          i.kind === "location" ||
          (r.value && i.value)) &&
          r.value !== i.value)) &&
      n.push({
        label: `${s}归属或位置`,
        prop: s,
        before:
          r.kind === "holder"
            ? `${r.value || "有人"}持有`
            : r.value,
        after:
          i.kind === "holder"
            ? `${i.value || "有人"}持有`
            : i.value,
        fromProp: r,
        toProp: i,
      });
  }
  return n;
}
function ke(e, t, n) {
  let s = {
    postures: new Map([...(e?.postures ?? []), ...t.postures]),
    props: new Map([...(e?.props ?? []), ...t.props]),
    propRegions: new Map([...(e?.propRegions ?? []), ...t.propRegions]),
    regions: new Map([...(e?.regions ?? []), ...t.regions]),
    doors: new Map([...(e?.doors ?? []), ...t.doors]),
    containments: new Map([...(e?.containments ?? []), ...t.containments]),
  };
  for (let [r, i] of t.props) {
    let o = e?.props.get(r);
    i.kind === "holder" &&
      !i.value &&
      o?.kind === "holder" &&
      o.value &&
      s.props.set(r, o);
  }
  for (let r of n)
    (s.props.delete(r), s.propRegions.delete(r), s.containments.delete(r));
  return s;
}
function re(e, t, n, s) {
  if (!le(e, t)) return !1;
  let r = e.match(new RegExp(`${M(t)}([^，。；]{0,28}?)(?:${n})`));
  if (!r) return !1;
  let i = r[1];
  if (
    /转述|复述|引用|描述|提到|回忆|看着|看见|望着|观察|注视|目送|要求|命令|示意|等待|劝|听见|听到|让|说(?:要|会)|(?:表示|声称|承诺|答应)(?:自己)?(?:要|会|把|将)|希望|想要|(?:说|说道|喊)[：:]|(?:他|她)(?:起|站|坐|拿|接|把|将)/.test(
      i,
    )
  )
    return !1;
  let o = i.replace(/从[^，。；]{1,12}?(?:手中|手里|手上)/g, "");
  return !s.some((a) => a !== t && o.includes(a));
}
function us(e, t, n, s) {
  let r = M(n),
    i = M(t);
  for (let o of V(e).split(/[。；;！？!?\n]/)) {
    let a = Le(o, s).filter((d) => !J.test(d)),
      c = a.filter((d) =>
        new RegExp(
          `(?:递向|递给|交给|送给|递到|交到|送到)[^，。；]{0,12}?${r}`,
        ).test(d),
      );
    if (
      !(
        c.length !== 1 ||
        !s.some(
          (d) =>
            d !== n &&
            re(
              c[0],
              d,
              `${i}(?:轻轻|轻|缓缓|慢慢|随即|立即)?(?:递向|递给|交给|送给)${r}`,
              s,
            ),
        )
      ) &&
      a.some((d) => re(d, n, "(?:接住|接过)(?:了)?$", s))
    )
      return !0;
  }
  return !1;
}
function Kn(e, t, n, s = "") {
  if (t.door || t.containment)
    return Ss(
      e,
      t,
      n,
      t.containment
        ? [
            t.prop,
            t.containment.from.container,
            ...(t.containment.to ? [t.containment.to.container] : []),
          ]
        : [],
      new Set(),
      s,
    );
  if (t.region)
    return Fe(e).some(
      (d) =>
        Bt(d, n, s).targets.get(Ue(t.region.to.actor, t.region.to.anchor))
          ?.side === t.region.to.side,
    );
  if (t.prop && t.propRegion)
    return (
      We(e, n, [t.prop], new Set(), s).facts.propRegions.get(t.prop) ===
      t.propRegion.to
    );
  let r = Le(e, n);
  if (t.actor) {
    let d = t.actor;
    return r.some((l) => re(l, d, Ae[t.after], n));
  }
  if (!t.prop || !t.toProp) return !1;
  let i = M(t.prop),
    o = t.toProp,
    a = /转述|复述|引用|描述|提到|回忆|要求|命令|示意|劝|(?:说|说道|喊)[：:]/,
    c =
      "(?:轻轻|轻|缓缓|慢慢|随即|立即)?";
  if (o.kind === "holder") {
    let d = M(o.value),
      l =
        "(?:(?:桌(?:子)?|茶几|柜(?:子)?|沙发|椅(?:子)?|床|地|包|袋|箱|盒|抽屉|口袋|手)(?:上|下|边|旁|里|内|中|面)的?)?",
      u = n.length
        ? `(?:(?:${n.map(M).join("|")})(?:递来|递过来|交来|送来)的)?`
        : "",
      f = `(?:拿起|拿过|接过|接住|拾起|捡起|端起|抱起|提起|抓起|取出)(?:了)?${l}${u}${i}`,
      m = `(?:(?:递给|交给|送给|交到)${d}|(?:递到|交到|送到)${d}(?:的)?(?:左手|右手|双手|手中|手里|手上))`;
    return (
      us(e, t.prop, o.value, n) ||
      r.some(
        (p) =>
          re(p, o.value, f, n) ||
          (!a.test(p) &&
            (new RegExp(`(?:把|将)${i}${c}${m}`).test(p) ||
              new RegExp(`${i}${c}${m}`).test(p))),
      )
    );
  }
  return r.some(
    (d) =>
      !a.test(d) &&
      new RegExp(
        `(?:把|将)?${i}${c}(?:放下|放在|放到|放回|搁在|搁到|摆在|摆到|移到|移回|搬到|推到|放置)`,
      ).test(d),
  );
}
function pt(e, t, n, s) {
  let r = V(e),
    i = Le(r, t).filter((d) => !J.test(d)),
    o = new Map(),
    a = (d, l, u, f) => o.set(d, { key: d, label: l, prop: u, destination: f });
  for (let d of i)
    for (let l of t)
      for (let [u, f] of Object.entries(Ae))
        re(d, l, f, t) && a(`actor:${l}:${u}`, `${l}${u}`);
  let c = i.join("。");
  for (let d of n) {
    if (s.has(d)) continue;
    for (let f of t)
      (us(r, d, f, t) ||
        Kn(
          c,
          {
            label: d,
            prop: d,
            before: "",
            after: f,
            toProp: { kind: "holder", value: f },
          },
          t,
        )) &&
        a(`prop:${d}:holder:${f}`, `${d}转为${f}持有`, d, {
          kind: "holder",
          value: f,
        });
    i.some((f) =>
      new RegExp(
        `^${te(d)}(?:已经|已)?被(?:拿起|端起|拾起|抱起)(?:了)?$`,
      ).test(f),
    ) &&
      a(`prop:${d}:holder:unknown`, `${d}已被持有`, d, {
        kind: "holder",
        value: "",
      });
    let l = M(d),
      u =
        "(?:轻轻|轻|缓缓|慢慢|随即|立即)?";
    for (let f of i) {
      let m = `${l}${u}(?:放下|放在|放到|放回|搁在|搁到|摆在|摆到|移到|移回|搬到|推到|放置)`,
        p = t.some((g) => re(f, g, m, t))
          ? f.match(
              new RegExp(
                `${m}((?:桌|茶几|柜|沙发|椅|床|地|门)[^，。；]{0,3}?(?:上|下|边|旁|前|后|里|内|面))?`,
              ),
            )
          : null;
      if (
        p ||
        t.some((g) =>
          re(
            f,
            g,
            `(?:放下|搁下|摆下)(?:了)?${l}`,
            t,
          ),
        )
      ) {
        let g = p?.[1] ?? "放下";
        a(`prop:${d}:location:${g}`, `${d}移到${g}`, d, {
          kind: "location",
          value: g,
        });
      }
    }
  }
  return [...o.values()];
}
function We(e, t, n, s, r = "") {
  let i = gt(),
    o = new Set(),
    a = new Set(),
    c = new Set(),
    d = new Set(),
    l = new Set(),
    u = V(e);
  for (let f of u.split(/[。；;！？!?\n]/)) {
    let m;
    for (let p of ce(f)) {
      if (/如果|假如|倘若|若是/.test(p)) break;
      if (W.test(p)) {
        m = void 0;
        continue;
      }
      if (J.test(p) || /他|她|对方|别人|有人/.test(p)) {
        m = void 0;
        continue;
      }
      let g = t.filter(($) => le(p, $));
      g.length === 1
        ? (m = g[0])
        : (g.length > 1 || t.some(($) => p.includes($))) && (m = void 0);
      let h = ve(p);
      if (!h) continue;
      let y = !g.length && m ? m + h : h,
        S = pt(y, t, n, s),
        E = oe(y, t, n, s, r);
      for (let [$, I] of E.containments) i.containments.set($, I);
      if (
        /(?:打开|拉开|推开|关上|关闭|合上|开门|关门)/.test(y) &&
        (t.some(($) =>
          re(
            y,
            $,
            "(?:打开|拉开|推开|关上|关闭|合上|开门|关门)",
            t,
          ),
        ) ||
          /^(?:房门|门扇|门)(?:打开|拉开|关上|关闭)/.test(y) ||
          tt(y, t, n, s).some(($) => $.target.endsWith("门"))) &&
        /门/.test(y) &&
        !se(e, "门") &&
        n.filter(($) => /门$/.test($)).length <= 1
      ) {
        (d.add("local"), i.doors.delete("local"));
        for (let [$, I] of E.doors) i.doors.set($, I);
      }
      let b = Bt(y, t, r);
      for (let $ of b.movers) {
        c.add($);
        for (let [I, x] of i.regions) x.actor === $ && i.regions.delete(I);
      }
      for (let [$, I] of E.regions) i.regions.set($, I);
      for (let $ of t) {
        let I = [
          ...new Set(
            S.flatMap((x) =>
              ["坐", "站", "跪", "躺"].filter(
                (k) => x.key === `actor:${$}:${k}`,
              ),
            ),
          ),
        ];
        I.length === 1
          ? (i.postures.set($, I[0]), o.add($))
          : re(y, $, os, t)
            ? (i.postures.delete($), o.add($))
            : E.postures.has($)
              ? i.postures.set($, E.postures.get($))
              : (I.length > 1 ||
                  (y.startsWith($) &&
                    /坐姿|站姿|跪姿|躺姿|座面|姿态|起身|站起|坐下|跪下|躺下/.test(
                      y.slice($.length),
                    ))) &&
                (i.postures.delete($), o.add($));
      }
      for (let $ of n) {
        if (s.has($)) continue;
        let I = E.propRegions.get($);
        I && i.propRegions.set($, I);
        let x = te($),
          k = y.match(
            new RegExp(
              `${x}[^，。；]{0,12}?(?:搬|移|提|带|送|递|拿|放)(到|往|进|入|出)(门|屋|房间|室)(内|外|里)?(?=$|后|并|且|继续|随后|然后)`,
            ),
          ),
          R = t.some((A) =>
            re(
              y,
              A,
              `(?:取出|拿出|抽出|拿起|取走)(?:了)?[^，。；]{0,16}?${x}|${x}[^，。；]{0,16}?(?:取出|拿出|抽出|拿起|取走|放回|放入|放进|塞入|塞进)`,
              t,
            ),
          );
        if (R) {
          (l.add($), i.containments.delete($));
          let A = E.containments.get($);
          if (A) i.containments.set($, A);
          else {
            let v = n.filter(
              (D) =>
                /(?:盒子?|箱子?|包|袋|口袋|抽屉)$/.test(D) &&
                D !== $ &&
                !s.has(D),
            );
            for (let D of v) {
              let C = (/(?:盒子?|箱子?)$/.test(D) ? it(D, v, y) : [D])
                .map(M)
                .join("|");
              C &&
                (new RegExp(
                  `${x}(?:重新|再|轻轻|缓缓|慢慢)*(?:放回|放入|放进|塞入|塞进)(?:${C})(?:里面|内|里|中)?(?=$|后|并|且)`,
                ).test(y)
                  ? i.containments.set($, { container: D, side: "inside" })
                  : new RegExp(
                      `从(?:${C})(?:的)?(?:里面|内|里|中)(?:取出|拿出|抽出)(?:了)?${x}|${x}从(?:${C})(?:的)?(?:里面|内|里|中)(?:取出|拿出|抽出)`,
                    ).test(y) &&
                    i.containments.set($, { container: D, side: "outside" }));
            }
          }
        }
        let P = !!(k && t.some((A) => re(y, A, M(k[0]), t)));
        k &&
          P &&
          (i.propRegions.set(
            $,
            k[3] === "外" || k[1] === "出" ? "外" : "内",
          ),
          a.add($));
        let T = [
          ...new Map(
            S.filter((A) => A.prop === $ && A.destination).map((A) => [
              JSON.stringify(A.destination),
              A.destination,
            ]),
          ).values(),
        ];
        if (
          T.length === 1 &&
          !(T[0].kind === "location" && T[0].value === "放下")
        ) {
          let A = T[0];
          (i.props.set(
            $,
            A.kind === "location" ? { ...A, value: as(A.value) } : A,
          ),
            a.add($));
        } else if (T.length > 1) (i.props.delete($), a.add($));
        else if (p.includes($)) {
          let A = E.props.get($);
          if (A) {
            let v = i.props.get($);
            (A.kind === "holder" &&
              !A.value &&
              v?.kind === "holder" &&
              v.value) ||
              i.props.set($, A);
          } else
            !new RegExp(
              `(?:拿着|持着|握着|端着|抱着|提着|手持|手握)${x}|${x}[^，。；]{0,12}?(?:手中|手里|手上|怀里|拿着|持着|握着|端着|抱着|提着)`,
            ).test(y) &&
              (T.length ||
                (g.length === 1 &&
                  new RegExp(`(?:把|将)${x}|${x}被`).test(y))) &&
              (i.props.delete($), a.add($), P || i.propRegions.delete($));
        }
        a.has($) && !R && (l.add($), i.containments.delete($));
      }
    }
  }
  for (let [f, m] of Li(e, n, s)) (i.containments.set(f, m), l.add(f));
  for (let [f, m] of nr(e, t, n, s))
    !i.containments.has(f) && !l.has(f) && i.containments.set(f, m);
  return {
    facts: i,
    affectedPostures: o,
    affectedProps: a,
    affectedRegions: c,
    affectedDoors: d,
    affectedContainments: l,
  };
}
function Gi(e, t, n, s, r = "") {
  return We(e, t, n, s, r).facts;
}
function Hi(e, t, n, s = []) {
  if (!new RegExp(Ae.站).test(e)) return [];
  let r = new Map(
      [...t.postures].filter(([, a]) => a === "站").map(([a]) => [a, !0]),
    ),
    i = new Set(),
    o = `${Ae.坐}|${Ae.跪}|${Ae.躺}|${os}`;
  for (let a of Le(e, n)) {
    let c = [...a.matchAll(new RegExp(`(?:${o}|${Ae.站})`, "g"))];
    for (let [d, l] of r) {
      let u = ir(a, n, s).get(d) === "坐" ? !1 : l;
      for (let f of c)
        re(a.slice(0, f.index + f[0].length), d, M(f[0]), n) &&
          (new RegExp(`^(?:${Ae.站})$`).test(f[0])
            ? (u && i.add(d), (u = !0))
            : (u = !1));
      (!c.length && We(a, n, [], new Set()).affectedPostures.has(d) && (u = !1),
        r.set(d, u));
    }
  }
  return [...i];
}
function it(e, t, n) {
  let s = e.match(/(盒|箱)(?:子)?$/)?.[1];
  if (!s) return [];
  let r = new Set([e, e.replace(/子$/, "")]);
  for (let i = 2; i < e.length; i++) {
    let o = e.slice(-i);
    t.filter((a) => a.endsWith(o)).length === 1 && r.add(o);
  }
  return (
    t.filter((i) => new RegExp(`${s}(?:子)?$`).test(i)).length === 1 &&
      (r.add(s), r.add(s + "子")),
    [...r].filter((i) => !se(n, i))
  );
}
function zn(e, t, n, s = !1) {
  let r = te(t),
    i = n,
    o = s
      ? "|(?:被(?:她|他)?|已|已经)?(?:重新|再)?(?:平)?(?:放回|放在)"
      : "";
  return Ee(V(e)).some(
    (a) =>
      !J.test(a) &&
      !/部分|一角|半张|图案|照片|印有/.test(a) &&
      (new RegExp(
        `${r}(?:仍然|依然|已经|仍|已)*(?:在|位于|放在|置于|留在|装在|露在|显露在${o})(?:打开的|已打开的|敞开的)?(?:${i})(?:里面|内|里|中)`,
      ).test(a) ||
        new RegExp(
          `(?:${i})(?:的)?(?:里面|内|里|中)(?:仍然|仍|已经|已)?(?:放着|放有|装着|装有|有|露出|露着)${r}(?=$|的|并|且|仍)`,
        ).test(a)),
  );
}
function bn(e, t, n, s) {
  let r = K(n);
  if (
    !r ||
    r.changeAt === "none" ||
    typeof t != "string" ||
    !t.trim() ||
    t.length > 800
  )
    return;
  let i = [...new Set(s.characters ?? [])]
      .map(_)
      .filter(Boolean)
      .sort((U, G) => G.length - U.length),
    o = [...new Set(s.props ?? [])]
      .map(_)
      .filter(Boolean)
      .sort((U, G) => G.length - U.length);
  if (!i.length || !o.length) return;
  let a = _(e),
    c = _(t);
  if (
    [a, c].some(
      (U) => W.test(U) || fe.test(U) || J.test(U) || /[“”「」『』"]/.test(U),
    )
  )
    return;
  let d = r.start + r.end + a + c,
    l = new Set(o.filter((U) => se(d, U))),
    u = o.filter((U) => /(?:盒子?|箱子?)$/.test(U) && !l.has(U)),
    f = [];
  for (let U of i)
    for (let G of o.filter((B) => !l.has(B)))
      for (let B of u.filter((H) => H !== G)) {
        let H = it(B, u, d)
          .map(M)
          .sort((De, an) => an.length - De.length)
          .join("|");
        if (!H) continue;
        let $e = te(G);
        !new RegExp(
          `^${M(U)}(?:把|将)?${$e}(?:重新|再|轻轻|缓缓|慢慢)*放回(?:${H})(?:里面|内|里|中)?[。.!！]?$`,
        ).test(a) ||
          !zn(r.start, G, H) ||
          !zn(r.end, G, H, !0) ||
          oe(r.end, i, o, l).props.get(G) ||
          f.push({ actor: U, prop: G, container: B, c: H });
      }
  if (f.length !== 1) return;
  let { actor: m, prop: p, container: g, c: h } = f[0],
    y = te(p),
    S = g.match(/(盒|箱)(?:子)?$/)[1],
    E = `(?:(?:${h})(?:的)?(?:盖子?|盖)?|${S}盖)`,
    w = new RegExp(
      `${E}(?:仍然|依然|已经|仍|已|保持)*(?:合上|盖上|关上|关闭|闭合)|(?:合上|盖上|关上|关闭|闭合)的(?:${h})`,
    );
  if (
    Ee(V(r.start)).some((U) => w.test(U)) ||
    i.some((U) => U !== m && c.includes(U)) ||
    o.some((U) => U !== p && U !== g && c.includes(U))
  )
    return;
  let b = "(?:的)?(?:里面|内|里|中)",
    $ = `(?:打开的|已打开的|敞开的)?(?:${h})`,
    I =
      "(?:轻轻|缓缓|慢慢|小心地|小心|平稳|稳稳|平静)*",
    x =
      "(?:取出|拿出|抽出|拿起|托起|捏起)",
    k = `(?:垂眼|低头)?(?:伸手)?(?:(?:(?:从|在)${$}${b})?${I}${x}(?:了)?${y}|(?:把|将)?${y}(?:从${$}${b})?${I}${x})`,
    R =
      p.endsWith("卡") && o.filter((U) => U.endsWith("卡")).length === 1
        ? "|(?:同一张)?卡"
        : "",
    P = `(?:(?:把|将)?(?:(?:同一张)?${y}|其${R}))?(?:重新|再|轻轻|缓缓|慢慢|平稳|稳稳|平静|平)*放回${$}(?:里面|内|里|中)?`,
    T = `(?:合上|盖上|关上|关闭)(?:(?:${h})(?:的)?(?:盖子?|盖)?|${S}盖)`,
    A = new RegExp(`(${k})|(${P})|(${T})`, "g"),
    v = new RegExp(
      `^(?:(?:左手|右手|双手)(?:仍然|仍)?)?(?:托着|持着|拿着|扶着)(?:打开的|已打开的)?(?:${h})$`,
    ),
    D = new RegExp(
      `^(?:低头)?看向(?:${h})${b}(?:露出的|放着的)?${y}$`,
    ),
    N = new RegExp(
      `^${E}(?:(?:仍然|依然|仍|依旧)(?:保持)?|保持)打开$`,
    ),
    C = new RegExp(
      `${E}(?:仍然|依然|已经|仍|已|保持)*打开`,
    ),
    Y = new RegExp(
      `${E}(?:仍然|依然|已经|仍|已|保持)*(?:合上|盖上|关上|关闭|闭合)`,
    ),
    q = Ee(V(_(r.start))),
    F = oe(r.start, i, o, l).postures.get(m),
    Be = !1,
    be = !1,
    de = !1,
    Re = !1,
    je = !1,
    Ge = new RegExp(
      `^看(?:了)?(?:一眼|(?:(?:同一张)?${y}${R})一眼)$`,
    ),
    Mn = (U) => (!be || de || Re || je || !Ge.test(U) ? !1 : ((je = !0), !0));
  for (let U of ce(c)) {
    let G = U;
    if (
      (G.startsWith(m) && ((Be = !0), (G = G.slice(m.length))),
      !Be || /他|她|对方|别人|有人/.test(G))
    )
      return;
    if (v.test(G) || D.test(G)) {
      if (be || de) return;
      continue;
    }
    if (
      (!be &&
        !de &&
        /^(?:坐着|坐在|站着|站在|跪着|跪在|躺着|躺在)/.test(G) &&
        F &&
        oe(m + G, i, o, l).postures.get(m) === F &&
        (q.includes(m + G) ||
          (F === "坐" && /^(?:坐着|坐在原位)$/.test(G)))) ||
      (de && !Re && /^(?:动作)(?:平稳|沉稳|平稳克制|沉稳克制)$/.test(G)) ||
      (de &&
        !Re &&
        N.test(G) &&
        q.some((H) => C.test(H)) &&
        !Ee(V(_(r.end))).some((H) => Y.test(H)))
    )
      continue;
    let B = 0;
    for (let H of G.matchAll(A)) {
      let $e = G.slice(B, H.index).replace(
        /(?:(?:稍作|短暂)?(?:停顿|停住)后|停(?:顿)?(?:一瞬|片刻|一下)后|随后|然后|接着|紧接着|随即|先|再|又|并且|并|用左手|用右手|用双手|左手|右手|双手|轻轻|缓缓|慢慢|小心地|小心|平稳|稳稳|平静)/g,
        "",
      );
      if ($e && !Mn($e)) return;
      if (H[1]) {
        if (be || de || Re) return;
        be = !0;
      } else if (H[2]) {
        if (!be || de || Re) return;
        de = !0;
      } else {
        if (!de || Re) return;
        Re = !0;
      }
      B = H.index + H[0].length;
    }
    if (G.slice(B) && !Mn(G.slice(B))) return;
  }
  if (
    !(!be || !de) &&
    !(
      je &&
      s.futureSourceActions?.some((U) =>
        Le(_(U), i).some(
          (G) =>
            G.startsWith(m) &&
            new RegExp(
              `看(?:了)?${y}一眼|看(?:了)?一眼${y}`,
            ).test(G),
        ),
      )
    )
  ) {
    if (Re) {
      let U = new RegExp(T);
      if (
        s.futureSourceActions?.some((G) =>
          Ee(V(_(G))).some((B) => {
            let H = B.match(U);
            return !!(
              H &&
              !J.test(B) &&
              !/(?:未|没)(?:曾|能)?$/.test(B.slice(0, H.index))
            );
          }),
        )
      )
        return;
    }
    return t;
  }
}
function jt(e, t, n, s) {
  let r = s.filter((a) => a.endsWith("门")),
    i = new Set(["门", "门扇", "房门"]);
  if (
    r.filter((a) => !i.has(a)).length > 1 ||
    se(t, "门") ||
    /另一扇|别的门|其他门|多扇|多道/.test(t)
  )
    return;
  let o = _(e);
  if (!(W.test(o) || fe.test(o) || J.test(o) || V(o) !== o))
    for (let a of n) {
      let c = `^${M(a)}(?:直接|一把|先|随即|缓缓|慢慢|轻轻|赶紧|立即|马上)*`,
        d = o.match(
          new RegExp(
            `${c}(打开|拉开|推开|开启|开)([\一-\鿿]{0,12}?门)[。.!！]?$`,
          ),
        ),
        l = d
          ? null
          : o.match(
              new RegExp(
                `${c}(?:把|将)([\一-\鿿]{0,12}?门)(拉开|推开|打开|开启)[。.!！]?$`,
              ),
            ),
        u = d?.[2] ?? l?.[1],
        f = d?.[1] ?? l?.[2];
      if (!u || !f || /心门|未来之门|希望之门|他|她|其|另一|别的|其他/.test(u))
        continue;
      let m = u.replace(/^同一扇/, ""),
        p = new Set(r.filter((S) => !i.has(S))),
        g = new Set(),
        h = (S) => {
          if ((g.add(S), !(i.has(S) || [...p].some((E) => E.endsWith(S))))) {
            for (let E of p) S.endsWith(E) && p.delete(E);
            p.add(S);
          }
        };
      h(m);
      for (let S of V(t).match(
        /入户门|正门|侧门|后门|大门|木门|铁门|玻璃门/g,
      ) ?? [])
        h(S);
      if (p.size > 1) return;
      let y = [
        ...new Set([...p, ...g, "门扇", "房门", "门"]),
      ]
        .sort((S, E) => E.length - S.length)
        .map(M)
        .join("|");
      return { actor: a, predicate: f, target: [...p][0] ?? m, noun: y };
    }
}
function rr(e, t, n, s) {
  let r = K(n);
  if (
    !r ||
    r.changeAt === "none" ||
    typeof t != "string" ||
    !t.trim() ||
    t.length > 800
  )
    return;
  let i = [...new Set(s.characters ?? [])]
      .map(_)
      .filter(Boolean)
      .sort((v, D) => D.length - v.length),
    o = [...new Set(s.props ?? [])].map(_).filter(Boolean),
    a = _(t),
    c = e + r.start + r.end + a,
    d = jt(e, c, i, o);
  if (!d || W.test(a) || fe.test(a) || J.test(a) || V(a) !== a) return;
  let l = En(r.start, o, i).get("local"),
    u = En(r.end, o, i).get("local");
  if (
    (l && l !== "full") ||
    (u && u !== "full") ||
    (l !== "full" && !/全开的|已全开的/.test(a))
  )
    return;
  let { actor: f, noun: m } = d;
  if (o.some((v) => !v.endsWith("门") && a.includes(v))) return;
  let p = `(?:全开的|已全开的|同一扇)?(?:${m})`,
    g = "(?:轻轻|缓缓|慢慢)*",
    h = `(?:(?:把|将)?${p}(?:先|轻轻|缓缓|慢慢)*(?:回带|带拢)(?:到|至)(?:半开|半掩)|(?:回带|带拢)${p}(?:到|至)(?:半开|半掩))`,
    y =
      d.predicate === "拉开" || d.predicate === "推开"
        ? M(d.predicate)
        : "(?:拉开|推开|打开)",
    S =
      "(?:向外|向内|向楼道方向|向室内方向)",
    E = `(?:(?:${S})?(?:(?:把|将)?${p}${g}${y}|${y}${p})(?:(?:到|至)(?:全开|敞开))?|(?:${S})?${g}${y}(?:到|至)(?:全开|敞开))`,
    w = new RegExp(`(${h})|(${E})`, "g"),
    b = i
      .filter((v) => v !== f)
      .map(M)
      .join("|"),
    $ = b
      ? new RegExp(
          `^(?:随后|然后|接着)?(?:(?:目光|视线|眼神)?(?:平静|平稳|坚定)*(?:看向|望向)(?:${b})|(?:目光|视线|眼神)(?:平静|平稳|坚定)*落在(?:${b})身上)$`,
        )
      : void 0,
    I = b ? `(?:从(?:${b})(?:前方|身前))?` : "",
    x = new RegExp(
      `^(?:面无表情地)?${I}(?:转身)?走向(?:门口|(?:${m})(?:边|旁)?)$`,
    ),
    k = new RegExp(
      `^(?:伸手|抬手)?握住(?:门把(?:手)?|${p}(?:的)?门把(?:手)?)$`,
    ),
    R = !1,
    P = !1,
    T = !1,
    A = !1;
  for (let v of ce(a)) {
    let D = v;
    if (
      (D.startsWith(f) && ((R = !0), (D = D.slice(f.length))),
      !R || /他|她|其|它|对方|别人|有人/.test(D))
    )
      return;
    if (!P && !T && !A && x.test(D)) {
      A = !0;
      continue;
    }
    if (T && $?.test(D)) continue;
    if (i.some((C) => C !== f && D.includes(C))) return;
    if (
      (!P && !T && k.test(D)) ||
      (T && /^侧身(?:让出|让开)通道$/.test(D)) ||
      (T && /^语气(?:平静|坚定|平静但坚定)$/.test(D))
    )
      continue;
    let N = 0;
    for (let C of D.matchAll(w)) {
      let Y = D.slice(N, C.index);
      if (
        (!P && !T ? Y.replace(/^从门(?:边|旁)/, "") : Y).replace(
          /(?:随后|然后|接着|紧接着|随即|先|再|并|立即|立刻|轻轻|缓缓|慢慢|伸手|抬手)/g,
          "",
        )
      )
        return;
      if (C[1]) {
        if (P || T) return;
        P = !0;
      } else {
        if (!P || T) return;
        T = !0;
      }
      N = C.index + C[0].length;
    }
    if (D.slice(N)) return;
  }
  return P && T ? { action: t, actor: f, approach: A } : void 0;
}
function fs(e) {
  let t =
    e.predicate === "拉开" || e.predicate === "推开"
      ? e.predicate
      : "打开";
  return `${e.actor}将已全开的${e.target}带拢至半开，再${t}同一扇${e.target}至全开。`;
}
function ms(e) {
  return `${e.target}开门前已全开，本段不能以扶门或全开到全开冒充原文开门`;
}
function Ji(e, t, n, s, r, i, o, a, c) {
  let d = r.sourceScope;
  if (
    !c ||
    !r.requireState ||
    !d ||
    r.source === void 0 ||
    !Number.isInteger(d.start) ||
    !Number.isInteger(d.end) ||
    d.start < 0 ||
    d.end < d.start ||
    d.end > d.source.length ||
    d.source.slice(d.start, d.end) !== r.source ||
    (r.precedingSource ?? "") !== d.source.slice(0, d.start)
  )
    return !1;
  let l = a.flatMap((h) =>
      (h.timeline ?? []).map((y) => ({
        shot: h,
        segment: y,
        state: K(y.continuityState),
      })),
    ),
    u = l.at(-1),
    f = ae(e, n);
  if (!u?.state || ae(u.shot, u.state) !== f) return !1;
  let m = [...l]
    .reverse()
    .find(
      (h) =>
        h.state &&
        (h.segment.dialogue?.trim() ||
          (h.state.changeAt !== "none" && h.state.evidence)),
    );
  if (!m?.state || !Gt({ ...m, state: m.state }, e, t, n, r, i)) return !1;
  let p = !1;
  for (let h of [...l].reverse()) {
    if (!h.state) return !1;
    if (h.state.changeAt === "none") continue;
    let y = Te(h.segment, h.state, r);
    if (!y) return !1;
    if (
      jt(y, y + h.state.start + h.state.end, i, o) &&
      En(h.state.end, o, i).get("local") === "full"
    ) {
      p = !0;
      break;
    }
  }
  if (!p) return !1;
  let g = rt([...(r.previous ?? []), ...a], i, o, r).lastFactsByDomain.get(f);
  return g?.doors.get("local") !== "full" ||
    g.postures.get(s.actor) !== "站" ||
    [...g.regions.values()].some(
      (h) => h.actor === s.actor && h.side === "外",
    )
    ? !1
    : ![n.start, n.end].some((h) => {
        let y = oe(h, i, o, new Set(), e.sceneName, void 0, g.regions);
        return (
          (y.postures.has(s.actor) && y.postures.get(s.actor) !== "站") ||
          (y.doors.has("local") && y.doors.get("local") !== "full") ||
          [...y.regions.values()].some(
            (S) => S.actor === s.actor && S.side === "外",
          )
        );
      });
}
function ps(e, t, n, s, r, i, o, a = []) {
  let c = r.sourceScope,
    d = r.source;
  if (
    !r.requireState ||
    !c ||
    d === void 0 ||
    !Number.isInteger(c.start) ||
    !Number.isInteger(c.end) ||
    c.start < 0 ||
    c.end < c.start ||
    c.end > c.source.length ||
    c.source.slice(c.start, c.end) !== d ||
    r.precedingSource !== c.source.slice(0, c.start)
  )
    return !1;
  let l = r.previous ?? [],
    u = l.at(-1),
    f = u?.timeline?.at(-1),
    m = K(f?.continuityState),
    p = ae(e, n);
  if (!u || !m || ae(u, m) !== p) return !1;
  let g = l
      .flatMap((k) =>
        (k.timeline ?? []).map((R) => ({
          shot: k,
          segment: R,
          state: K(R.continuityState),
        })),
      )
      .reverse()
      .find(
        (k) =>
          k.state &&
          (k.segment.dialogue?.trim() ||
            (k.state.changeAt !== "none" && k.state.evidence)),
      ),
    h = a[0] ?? e,
    y = a[0]?.timeline?.[0] ?? t,
    S = K(y.continuityState);
  if (!g?.state || !S || !Gt({ ...g, state: g.state }, h, y, S, r, i))
    return !1;
  let E = rt(l, i, o, r).lastFactsByDomain.get(p),
    w = (k) =>
      k?.doors.get("local") === "full" &&
      k.postures.get(s.actor) === "站" &&
      ![...k.regions.values()].some(
        (R) => R.actor === s.actor && R.side === "外",
      );
  if (!w(E)) return !1;
  let b = oe(n.start, i, o, new Set(), e.sceneName, "start", E?.regions),
    $ = oe(n.end, i, o, new Set(), e.sceneName, void 0, E?.regions);
  if (
    [b, $].some(
      (k) =>
        (k.postures.has(s.actor) && k.postures.get(s.actor) !== "站") ||
        (k.doors.has("local") && k.doors.get("local") !== "full") ||
        [...k.regions.values()].some(
          (R) => R.actor === s.actor && R.side === "外",
        ),
    )
  )
    return !1;
  if (!a.length) return !0;
  let I = a.at(-1),
    x = K(I?.timeline?.at(-1)?.continuityState);
  return !I || !x || ae(I, x) !== p
    ? !1
    : w(rt([...l, ...a], i, o, r).lastFactsByDomain.get(p));
}
function gs(e, t, n, s) {
  if (!t) return e;
  let r = new Set(s.filter((a) => se(e.start + e.end, a))),
    i = oe(e.start, n, s, r),
    o = [...t.containments].filter(
      ([a, c]) =>
        c.side === "inside" &&
        !r.has(a) &&
        !r.has(c.container) &&
        !t.props.has(a) &&
        !i.props.has(a) &&
        !i.containments.has(a),
    );
  return o.length
    ? {
        ...e,
        start:
          e.start +
          "。" +
          o.map(([a, c]) => `${a}在${c.container}内。`).join(""),
      }
    : e;
}
function Qn(e, t, n, s, r) {
  let i = gs(t, r, n, s);
  if (!e.includes("放回") || i.changeAt === "none") return;
  let o = new Set(s.filter((d) => se(e + i.start + i.end, d))),
    a = oe(i.start, n, s, o).containments,
    c = [];
  for (let [d, l] of a)
    if (!(l.side !== "inside" || !/(?:盒子?|箱子?)$/.test(l.container)))
      for (let u of n) {
        let f = `${u}先从${l.container}内拿起${d}，随后把${d}重新放回${l.container}内。`;
        bn(e, f, i, { characters: n, props: s }) &&
          c.push({ actor: u, prop: d, container: l.container, action: f });
      }
  return c.length === 1 ? c[0] : void 0;
}
function Xn(e, t, n, s, r, i, o, a, c) {
  let d = r.sourceScope;
  if (
    !c ||
    !r.requireState ||
    !d ||
    r.source === void 0 ||
    !Number.isInteger(d.start) ||
    !Number.isInteger(d.end) ||
    d.start < 0 ||
    d.end < d.start ||
    d.end > d.source.length ||
    d.source.slice(d.start, d.end) !== r.source ||
    (r.precedingSource ?? "") !== d.source.slice(0, d.start)
  )
    return !1;
  let l = r.previous ?? [],
    u = [...l, ...a],
    f = u.flatMap((R) =>
      (R.timeline ?? []).map((P) => ({
        shot: R,
        segment: P,
        state: K(P.continuityState),
      })),
    ),
    m = f.at(-1),
    p = ae(e, n);
  if (!m?.state || ae(m.shot, m.state) !== p) return !1;
  let g = [...f]
    .reverse()
    .find(
      (R) =>
        R.state &&
        (R.segment.dialogue?.trim() ||
          (R.state.changeAt !== "none" && R.state.evidence)),
    );
  if (!g?.state || !Gt({ ...g, state: g.state }, e, t, n, r, i)) return !1;
  let h = rt(u, i, o, r).lastFactsByDomain.get(p),
    y = h?.containments.get(s.prop);
  if (
    !y ||
    y.side !== "inside" ||
    y.container !== s.container ||
    h?.props.has(s.prop)
  )
    return !1;
  let S = o.filter((R) => /(?:盒子?|箱子?)$/.test(R)),
    E = it(
      s.container,
      S,
      f.map((R) => (R.state ? R.state.start + R.state.end : "")).join(""),
    );
  if (!E.length) return !1;
  let w = E.map(M)
      .sort((R, P) => P.length - R.length)
      .join("|"),
    b = s.container.match(/(盒|箱)(?:子)?$/)[1],
    $ = `(?:(?:${w})(?:的)?(?:盖子?|盖)?|${b}盖)`,
    I = new RegExp(
      `${$}(?:仍然|依然|已经|仍|已|保持)*(?:合上|盖上|关上|关闭|闭合)|(?:合上|盖上|关上|关闭|闭合)(?:了)?${$}`,
    ),
    x = (R) => Ee(V(R)).some((P) => !J.test(P) && I.test(P));
  if (x(n.start) || x(n.end)) return !1;
  let k = l.flatMap((R) => R.timeline ?? []).length;
  for (let R = f.length - 1; R >= 0; R--) {
    let P = f[R],
      T = P.state;
    if (!T || ae(P.shot, T) !== p || x(T.end)) return !1;
    if (T.changeAt === "none") continue;
    let A = R < k ? P.segment.verifiedSourceAction : Te(P.segment, T, r);
    if (!A || !T.evidence || !d.source.includes(T.evidence) || x(A)) return !1;
    let v = Fe(A).some((N) =>
        new RegExp(
          `(?:打开|揭开)(?:那个|那只|这个|这只)?(?:${w})(?=$|的|并|且)`,
        ).test(N),
      ),
      D = nr(A, i, o, new Set()).get(s.prop);
    if (v && D?.side === "inside" && D.container === s.container) return !0;
  }
  return !1;
}
function qi(e, t, n, s, r, i) {
  if (!e.includes("放回")) return [];
  let o = r.filter((l) => /(?:盒子?|箱子?)$/.test(l) && !i.has(l)),
    a = Le(e, s),
    c = Ee(V(t)).filter((l) => !J.test(l)),
    d = new Set();
  for (let l of r.filter((u) => !i.has(u)))
    for (let u of o.filter((f) => f !== l)) {
      let f = it(u, o, t + e)
        .map(M)
        .sort((S, E) => E.length - S.length)
        .join("|");
      if (!f) continue;
      let m = n.containments.get(l),
        p = te(l);
      if (
        !(
          (m?.container === u && m.side === "inside") ||
          c.some(
            (S) =>
              !/部分|一角|半张|图案|照片|印有/.test(S) &&
              (new RegExp(
                `${p}(?:仍然|依然|已经|仍|已)?(?:在|位于|放在|置于|留在|装在|露在|显露在)(?:${f})(?:里面|内|里|中)`,
              ).test(S) ||
                new RegExp(
                  `(?:${f})(?:的)?(?:里面|内|里|中)(?:仍然|仍|已经|已)?(?:放着|放有|装着|装有|有|露出|露着)${p}(?=$|的|并|且|仍)`,
                ).test(S)),
          )
        )
      )
        continue;
      let h = !1,
        y = new RegExp(
          `(?:拿出|取出|抽出|拿起|取走)(?:了)?${p}|(?:把|将)${p}(?:拿出|取出|抽出|拿起|取走)`,
        );
      for (let S of a) {
        let E = S.match(
            new RegExp(
              `${p}(?:重新|再|轻轻|缓缓|慢慢)*放回(?:${f})(?=$|内|里|中|后|并|且|然后|随后)`,
            ),
          ),
          w = E ? S.slice(0, E.index) : S;
        (s.some((b) => re(w, b, y.source, s)) && (h = !0),
          E &&
            !h &&
            s.some((b) => re(S, b, M(E[0]), s)) &&
            d.add(`${l}放回${u}`),
          s.some((b) => re(S, b, y.source, s)) && (h = !0));
      }
    }
  return [...d];
}
function hs(e, t, n, s, r, i, o = !0, a = "") {
  if (!n) return t;
  let c = ke(e, gt(), i),
    d = We(n, s, r, i, a);
  for (let u of d.affectedPostures) c.postures.delete(u);
  for (let u of d.affectedProps) (c.props.delete(u), c.propRegions.delete(u));
  for (let u of d.affectedDoors) c.doors.delete(u);
  for (let u of d.affectedContainments) c.containments.delete(u);
  for (let [u, f] of c.regions)
    d.affectedRegions.has(f.actor) && c.regions.delete(u);
  let l = o ? d.facts : gt();
  return ke(ke(c, l, i), t, i);
}
function Wi(e, t, n) {
  if (e.includes(t)) return !0;
  let s = n.filter((r) => /杯(?:子)?$/.test(r));
  return (
    s.length === 1 &&
    s[0] === t &&
    !se(e, "杯") &&
    /杯(?:身|柄|口|沿)/.test(e)
  );
}
function sr(e, t, n, s, r, i, o) {
  if (
    !o.requireState ||
    n.changeAt === "none" ||
    !s ||
    W.test(_(s)) ||
    fe.test(_(s)) ||
    J.test(s) ||
    V(s) !== s
  )
    return;
  let a = _(s),
    c = r.filter((I) => a.includes(I));
  if (
    c.length !== 1 ||
    (!a.startsWith(c[0] + "（") && !a.startsWith(c[0] + "("))
  )
    return;
  let d = c[0],
    l = a.slice(d.length);
  if (!/双手[^，。；\n]{0,8}(?:揉搓|搓出|搓洗)/.test(l)) return;
  let u = [
      ...l.matchAll(
        /(?:冲洗|清洗|搓洗|冲)([\p{Script=Han}]{2,20})(?=[，。；）)])/gu,
      ),
    ].map((I) => I[1]),
    f = (e.structuredPrompt?.props ?? []).map(_),
    m = u.flatMap((I) => {
      let x = f.filter((k) => k.endsWith(I));
      return x.length === 1 ? [x[0]] : [];
    });
  if (new Set(m).size !== 1) return;
  let p = m[0];
  if (
    !i.includes(p) ||
    /另[一两]|另一|各自|各人|每[人个只件]|两[块件条]|数[块件条]/.test(
      n.start + n.end + a,
    )
  )
    return;
  let g = new Set(i.filter((I) => se(n.start + n.end + a, I))),
    h = oe(n.start, r, i, g, e.sceneName),
    y = oe(n.end, r, i, g, e.sceneName),
    S = h.props.get(p),
    E = y.props.get(p);
  if (
    S?.kind !== "holder" ||
    E?.kind !== "holder" ||
    E.value !== d ||
    !S.value ||
    S.value === d
  )
    return;
  let w = S.value,
    b = e.structuredPrompt?.characters ?? [];
  if (
    !b.includes(d) ||
    !b.includes(w) ||
    !n.start.includes(d) ||
    !n.start.includes(w) ||
    /电话(?:另一端|另一头|那头)|画外音|未出镜|不出镜|离场|不在场/.test(n.start)
  )
    return;
  let $ = o.sourceActionProofs?.findIndex((I) => I.action === s) ?? -1;
  if (
    !($ < 0) &&
    !o.sourceActionProofs
      .slice($ + 1)
      .some(
        (I) =>
          _(I.action).startsWith(d) &&
          /接过|接住|拿过|递给|交给/.test(I.action) &&
          u.some((x) => I.action.includes(x)),
      )
  )
    return {
      prop: p,
      giver: w,
      actor: d,
      action: `${d}从${w}手中接过同一件${p}，${w}松手；随后按原文完成：${s}`,
    };
}
function Ki(e, t = {}) {
  let n = [...(t.previous ?? []), ...e],
    s = Ie(n, "characters", t.characters),
    r = Ie(n, "props", t.props);
  return e.flatMap((i, o) =>
    (i.timeline ?? []).flatMap((a, c) => {
      let d = K(a.continuityState),
        l = d && d.changeAt !== "none" ? Te(a, d, t) : void 0,
        u = d && l ? sr(i, a, d, l, s, r, t) : void 0;
      return u && a.action === u.action
        ? [{ shotIndex: o + 1, segmentIndex: c + 1, ...u }]
        : [];
    }),
  );
}
function Fe(e) {
  return Ee(V(e)).filter((t) => !J.test(t));
}
function ir(e, t, n = []) {
  let s = new Map();
  for (let r of Fe(e)) {
    for (let i of s.keys())
      for (let [o, a] of Object.entries(Ae)) re(r, i, a, t) && s.set(i, o);
    for (let i of t) {
      let o = r.match(
        new RegExp(
          `^${M(i)}(?:已经|已|直接|先|随即|立即|随后|然后|轻轻|缓缓)*(?:搀扶|扶(?:着|住)?)([^，。；]{1,24}?)(?:(?:在|到|至)[^，。；]{1,16}?)?(?:落座|坐下|坐回)(?=$|并|且|后|随后|然后)`,
        ),
      );
      if (!o) continue;
      let a = o[1].replace(/^(?:自己的|自己)/, ""),
        c = t.includes(a)
          ? [a]
          : [
              ...new Set(
                n
                  .filter(
                    (d) =>
                      d.actor === i && d.role === a && t.includes(d.character),
                  )
                  .map((d) => d.character),
              ),
            ];
      c.length === 1 && c[0] !== i && s.set(c[0], "坐");
    }
  }
  return s;
}
function Ss(e, t, n, s, r, i = "", o = []) {
  let a = We(e, n, s, r, i);
  if (t.door) {
    let u = a.facts.doors.get(t.door.anchor);
    return u
      ? u === t.door.to
      : a.affectedDoors.has(t.door.anchor) &&
          (t.door.to === "closed"
            ? /关上|关闭|合上|关门/.test(e)
            : /打开|拉开|推开|开门/.test(e));
  }
  if (t.containment && t.prop) {
    let u = a.facts.containments.get(t.prop);
    return t.containment.to
      ? !!(
          u &&
          u.container === t.containment.to.container &&
          u.side === t.containment.to.side
        )
      : a.affectedContainments.has(t.prop) &&
          a.facts.props.get(t.prop)?.kind === "holder";
  }
  if (t.prop && t.propRegion)
    return a.facts.propRegions.get(t.prop) === t.propRegion.to;
  if (t.region) {
    let u = t.region.to;
    return (
      a.facts.regions.get(Ue(u.actor, u.anchor))?.side === u.side ||
      Fe(e).some((f) =>
        tr(f, n, i, o).some(
          (m) =>
            (m.actor === u.actor || m.passenger === u.actor) &&
            m.anchor === u.anchor &&
            m.side === u.side,
        ),
      )
    );
  }
  if (t.actor) {
    let u = ir(e, n, o).get(t.actor);
    if (u) return u === t.after;
    let f = a.facts.postures.get(t.actor);
    return f ? f === t.after : a.affectedPostures.has(t.actor);
  }
  if (!t.prop || !t.toProp) return !1;
  let c = a.facts.props.get(t.prop),
    d = t.toProp;
  if (c)
    return (
      c.kind === d.kind &&
      ((c.kind === "holder" && (!c.value || !d.value)) || c.value === d.value)
    );
  let l = Fe(e).filter((u) => Wi(u, t.prop, s));
  if (d.kind === "location") {
    if (
      pt(e, n, s, r).some(
        (f) =>
          f.prop === t.prop &&
          f.destination?.kind === "location" &&
          f.destination.value === "放下",
      )
    )
      return !0;
    let u = d.value.match(/^(桌|茶几|柜|椅|床|地)(?:子)?(?:面|上)$/)?.[1];
    return (
      a.affectedProps.has(t.prop) &&
      l.some((f) =>
        u
          ? new RegExp(`${M(u)}(?:子)?(?:面|上)`).test(f)
          : f.includes(d.value),
      )
    );
  }
  return l.some(
    (u) =>
      (a.affectedProps.has(t.prop) ||
        /左手|右手|双手|手中|手里|手上|怀里|杯身|杯柄/.test(u)) &&
      (!d.value || u.includes(d.value)),
  );
}
function zi(e, t) {
  let n = [],
    s = V(e),
    r = -1,
    i = 0,
    o = !1;
  for (let a = 0; a < s.length; a++) {
    let c = s[a];
    if (c === "（" || c === "(")
      (i === 0 ? ((r = a), (o = !1)) : (o = !0), i++);
    else if ((c === "）" || c === ")") && i > 0) {
      if ((i--, i !== 0 || o)) continue;
      let d =
          s.lastIndexOf(
            `
`,
            r - 1,
          ) + 1,
        l = s.slice(d, r).trim(),
        u = t.find((m) => new RegExp(`^${M(m)}\\s*[：:]$`).test(l));
      if (l && !u) continue;
      let f = s.slice(r + 1, a).trim();
      if (!f || W.test(f)) continue;
      ((f = f
        .split(/([，,。；;！？!?\n])/)
        .map((m) =>
          /(?:已经|早已|此前|曾经|曾|已)(?:接住|接过|拿起|拾起|捡起|端起|抱起|提起|抓起|取出|放下|放在|放到|起身|站起|坐下|落座)/.test(
            m,
          )
            ? ""
            : m,
        )
        .join("")),
        u && !t.some((m) => le(ce(f)[0] ?? "", m)) && (f = u + f),
        f && n.push(f));
    }
  }
  return n;
}
function Qi(e, t) {
  if (e.key === t.key) return !0;
  if (
    !e.prop ||
    e.prop !== t.prop ||
    e.destination?.kind !== "location" ||
    t.destination?.kind !== "location"
  )
    return !1;
  let n = e.destination.value,
    s = t.destination.value,
    r = (i) => i.replace(/^(桌|茶几|柜|椅|床|地)(?:子)?(?:面|上)$/, "$1上");
  return n === "放下" || s === "放下" || r(n) === r(s);
}
function Z(e, t) {
  if (!t) return;
  let n = e.indexOf(t);
  return n >= 0 && e.indexOf(t, n + 1) < 0 ? n : void 0;
}
var ys =
    /(?:说完|讲完)(?:最后(?:一|这)?句|最后这一句|本句|这一句|这句话|本段|这一段|整段|全部台词|这段话)?(?:之)?后|(?:最后(?:一|这)?句|最后这一句|本句|这一句|这句话|本段|这一段|整段|全部台词|这段话)(?:结束|说完|讲完)(?:之)?后/;
var yn = (e) => e.replace(/[\s\p{P}]/gu, "");
function ot(e, t) {
  let n = [],
    s = -1,
    r = 0,
    i = !1;
  for (let o = 0; o < e.length; o++) {
    let a = e[o];
    if (a === "（" || a === "(") (r ? (i = !0) : ((s = o), (i = !1)), r++);
    else if ((a === "）" || a === ")") && r) {
      if (--r || i) continue;
      let c =
          e.lastIndexOf(
            `
`,
            s - 1,
          ) + 1,
        d = e.slice(c, s).trim(),
        l = t.find((u) => new RegExp(`^${M(u)}\\s*[：:]$`).test(d));
      if (d && !l) continue;
      n.push({
        start: l ? c : s,
        end: o + 1,
        bodyStart: s + 1,
        bodyEnd: o,
        body: e.slice(s + 1, o),
        actor: l,
      });
    }
  }
  return n;
}
function Es(e, t) {
  let n = [...new Set(t.characters)].map(_).filter(Boolean),
    s = [...e.matchAll(/^(?:第[^\n：:]{1,12}幕|场景)\s*[：:][^\n]+/gm)],
    r = ot(e, n),
    i = [];
  for (let o of e.matchAll(/^[^\n]+/gm)) {
    let a = o[0].trim(),
      c = a.search(/[：:]/),
      d = (c < 0 ? a : a.slice(0, c)).trim();
    if (c >= 0 && (!st(d, n) || n.includes(d))) continue;
    let l = o.index + o[0].indexOf(d),
      u = l + d.length;
    r.some((f) => l >= f.start && u <= f.end) ||
      !d.split(/[。；;！？!?]/).some((f) => n.some((m) => le(_(f), m))) ||
      r.push({ start: l, end: u, bodyStart: l, bodyEnd: u, body: d });
  }
  r.sort((o, a) => o.start - a.start);
  for (let [o, a] of s.entries()) {
    if (/闪回|梦境|梦中|回忆/.test(a[0])) continue;
    let c = a[0].replace(/^[^：:]+[：:]\s*/, "").trim(),
      d =
        t.scenes?.find((y) => _(y) === _(c)) ??
        (!t.scenes?.length && /(?:客厅|室|屋|房间|门口|厨房)$/.test(c)
          ? c
          : void 0);
    if (!d) continue;
    let l = a.index,
      u = l + a[0].length,
      f = s[o + 1]?.index ?? e.length,
      m = r.filter((y) => y.start >= u && y.end <= f),
      p = gt(),
      g = new Set(),
      h = new Set();
    for (let y of m) {
      let S = y.actor ? y.actor + y.body : y.body;
      for (let E of Le(S, n)) {
        let w = oe(E, n, [], new Set(), d);
        for (let b of n) {
          let I =
            re(E, b, Ae.站, n) &&
            !new RegExp(
              `^${M(b)}(?:此前|原本)?(?:已经|早已|已)(?:起身|站起|站(?:了)?起来)`,
            ).test(E);
          (I &&
            !g.has(b) &&
            !h.has(b) &&
            p.postures.get(b) !== "站" &&
            (i.push({
              source: e,
              heading: a[0],
              headingStart: l,
              headingEnd: u,
              sceneName: d,
              actor: b,
              riseEvidence: y.body,
              riseStart: y.bodyStart,
              riseEnd: y.bodyEnd,
            }),
            h.add(b)),
            !I && w.postures.get(b) === "站" && g.add(b));
        }
        for (let [b, $] of w.postures) p.postures.set(b, $);
      }
    }
  }
  return i;
}
function ar(e, t) {
  return (e.sourceSetupProofs ?? []).filter((n) =>
    Es(n.source, { characters: t, scenes: [n.sceneName] }).some(
      (s) => JSON.stringify(s) === JSON.stringify(n),
    ),
  );
}
var nt = (e) => JSON.stringify([e.source, e.headingStart, e.actor]);
function Is(e, t, n, s) {
  if (t.changeAt === "none") return;
  let r = Te(e, t, s);
  if (
    !r ||
    !r
      .split(/\r?\n/)
      .some(
        (d) =>
          d.trim() === n.riseEvidence.trim() ||
          d.trim() === n.actor + n.riseEvidence.trim(),
      )
  )
    return;
  let i = ot(n.source, [n.actor]).filter(
    (d) =>
      d.body.trim() === n.riseEvidence.trim() &&
      (d.actor === n.actor || (!d.actor && d.body.trim().startsWith(n.actor))),
  );
  if (
    i.length
      ? i.length !== 1 || i[0].bodyStart !== n.riseStart
      : Z(n.source, n.riseEvidence) !== n.riseStart
  )
    return;
  let o = Z(t.evidence, n.riseEvidence);
  if (o === void 0) return;
  let a = n.riseStart - o,
    c = s.sourceScope;
  if (
    !(
      !c ||
      c.source !== n.source ||
      a < c.start ||
      a + t.evidence.length > c.end ||
      n.source.slice(a, a + t.evidence.length) !== t.evidence
    )
  )
    return a;
}
function Yn(e, t, n, s) {
  let r = s?.sourceScope,
    i =
      r &&
      r.source === n.source &&
      Number.isInteger(r.start) &&
      Number.isInteger(r.end) &&
      r.start >= 0 &&
      r.end <= r.source.length &&
      r.start <= r.end &&
      s?.source === r.source.slice(r.start, r.end);
  if (r && !i) return;
  let o = i && s ? Is(e, t, n, s) : void 0;
  if (o !== void 0) return o;
  for (let a of [t.evidence, e.dialogue?.trim(), e.verifiedSourceAction]) {
    if (!a) continue;
    if (i) {
      let d = Z(r.source.slice(r.start, r.end), a);
      if (d !== void 0) return r.start + d;
      continue;
    }
    let c = Z(n.source, a);
    if (c !== void 0) return c;
  }
}
function xs(e, t, n, s, r, i, o, a, c = !1, d) {
  if (!i.sourceScope) return e;
  let l = e ? ke(void 0, e, new Set()) : void 0;
  for (let u of o) {
    if (_(ne(t)) !== _(u.sceneName) || a.has(nt(u))) continue;
    let f = Yn(n, s, u, i),
      m = i.sourceScope,
      p =
        m?.source === u.source &&
        Number.isInteger(m.start) &&
        Number.isInteger(m.end) &&
        m.start >= 0 &&
        m.end <= m.source.length &&
        m.start <= m.end &&
        i.source === m.source.slice(m.start, m.end);
    if (
      (f === void 0 && p && (f = d?.get(nt(u))),
      f === void 0 &&
        c &&
        p &&
        m.start <= u.headingStart &&
        m.end > u.headingEnd &&
        !m.source.slice(m.start, u.headingStart).trim() &&
        (f = u.headingEnd),
      f === void 0 || f < u.headingEnd || f > u.riseEnd)
    )
      continue;
    let g = r && K(r.continuityState),
      h = g ? Yn(r, g, u) : void 0,
      y = p && m.start <= u.headingStart && m.end >= u.headingEnd;
    if ((h !== void 0 && h >= u.headingEnd) || !y) {
      a.add(nt(u));
      continue;
    }
    (l?.postures.delete(u.actor), a.add(nt(u)));
  }
  return l;
}
function bs(e, t, n, s) {
  let r = e.dialogue?.trim(),
    i = e.speaker?.trim();
  if (!r || !i || !s.includes(i)) return;
  let o = ot(t, s);
  for (let a = t.indexOf(r, n); a >= 0; a = t.indexOf(r, a + 1)) {
    if (o.some((d) => a >= d.start && a < d.end)) continue;
    let c =
      t.lastIndexOf(
        `
`,
        a - 1,
      ) + 1;
    if (new RegExp(`^\\s*${M(i)}\\s*[：:]`).test(t.slice(c, a)))
      return { position: a, end: a + r.length };
  }
}
function Zn(e) {
  return W.test(e) || /[“”「」『』"]/.test(e)
    ? !1
    : Ee(e)
        .map((t) => t.replace(/(?:站起|坐下|拿起|接住|走出|递出)的/g, ""))
        .some(
          (t) =>
            !J.test(t) &&
            !/(?:已经|早已|此前|曾经|曾|已)(?:接住|接过|拿起|放下|放在|放到|起身|站起|坐下|打开|关上)/.test(
              t,
            ) &&
            /塞(?:进|入)|放(?:入|进)|进屋|走(?:进|出)|跑(?:进|出|到)|跨(?:过)?门槛|进入(?:屋|门|室|客厅|房)|离开(?:客厅|房|屋|门)|开门|关门|换上|脱下|坐下|坐到|起身|站起|站(?:了)?起来|跪下|躺下|拿起|拿过|接住|接过|递给|递向|递出|放下|(?:把|将)[^，。；]{1,50}?(?:放在|放到|放回|打开|关上)|(?:门|房门)(?:打开|关上)|(?:^|[^的])打开(?!的)|关上(?!的)/.test(
              t,
            ),
        );
}
function Rs(e, t, n) {
  if (!t.requireState || t.source === void 0 || !e.evidence) return;
  let s = t.source,
    r = Z(s, e.evidence);
  if (r === void 0) return;
  let i = ot(s, n).filter(
    (m) => r >= m.start && r + e.evidence.length <= m.end,
  );
  if (i.length !== 1) return;
  let o = i[0];
  if (W.test(o.body) || J.test(o.body) || /[“”「」『』"]/.test(o.body)) return;
  let a = [...o.body.matchAll(/[^，,。；;！？!?\n]+[，,。；;！？!?\n]?/g)].map(
      (m) => ({
        text: m[0],
        start: o.bodyStart + m.index,
        end: o.bodyStart + m.index + m[0].length,
      }),
    ),
    c = a.filter((m) => m.start < r + e.evidence.length && m.end > r);
  if (!c.length) return;
  let d = o.actor;
  for (let m of a) {
    if (m.start >= c[0].start) break;
    let p = _(m.text).replace(/[，,。；;！？!?]+$/, ""),
      g = n.filter((h) => le(p, h));
    (g.length === 1
      ? (d = g[0])
      : (g.length > 1 ||
          n.some((h) => p.includes(h)) ||
          W.test(p) ||
          fe.test(p)) &&
        (d = void 0),
      /[。；;！？!?]$/.test(m.text) && !o.actor && (d = void 0));
  }
  let l = s.slice(c[0].start, c.at(-1).end).trim(),
    u = _(c[0].text).replace(/[，,。；;！？!?]+$/, "");
  if (!n.filter((m) => le(u, m)).length && d && !n.some((m) => u.includes(m)))
    if (/^[她他]/.test(l)) {
      if (!o.actor || n.some((m) => m !== d && o.body.includes(m))) return;
      l = l.replace(/^[她他]/, d);
    } else l = d + l;
  if (
    !(!n.some((m) => le(ce(l)[0] ?? "", m)) && !/^门(?:关上|打开)/.test(l)) &&
    !(fe.test(l) || l.length > 800)
  )
    return { action: l, stage: o, motion: Zn(l) };
}
function rs(e, t = "") {
  let n = e.replace(/[\s（）()：:。；;，,.！？!?]/g, "");
  return !n || !!(t && n === t);
}
function $s(e, t) {
  let n = [],
    s = [],
    r = {
      "“": "”",
      "「": "」",
      "『": "』",
      "‘": "’",
      '"': '"',
    },
    i = "";
  for (let o = 0; o < e.length; o++) {
    let a = e[o];
    if (i) {
      a === "\\" && i === '"' ? o++ : a === i && (i = "");
      continue;
    }
    if (r[a]) {
      i = r[a];
      continue;
    }
    if (a === "（" || a === "(") s.push({ open: a, start: o });
    else if (a === "）" || a === ")") {
      let c = s.at(-1);
      if (
        !c ||
        (c.open === "（" ? a !== "）" : a !== ")") ||
        (s.pop(), s.length)
      )
        continue;
      let d =
          e.lastIndexOf(
            `
`,
            c.start - 1,
          ) + 1,
        l = /^\s*([^\n：:（）()“”「」『』‘’"]{1,80})[：:]/.exec(
          e.slice(d, c.start),
        );
      if (!l) continue;
      let u = c.start + 1;
      for (; u < o && /\s/u.test(e[u]); ) u++;
      let f = st(l[1], t) || l[1].trim();
      f && n.push({ actor: f, bodyStart: u, bodyEnd: o });
    }
  }
  return n;
}
function Te(e, t, n) {
  let s = n.source,
    r = e.verifiedSourceAction;
  if (
    !n.requireState ||
    s === void 0 ||
    !r ||
    !t.evidence ||
    !n.sourceActionProofs?.some(
      (a) =>
        typeof a.action == "string" &&
        typeof a.evidence == "string" &&
        a.action === r &&
        a.evidence === t.evidence,
    ) ||
    r.length > 800 ||
    !s.includes(t.evidence)
  )
    return;
  let i = r
    .split(/\r?\n/)
    .map((a) => a.trim())
    .filter(Boolean);
  if (!i.length) return;
  let o = $s(
    s,
    n.characters ?? n.sourceCues?.map((a) => a.speaker).filter(Boolean) ?? [],
  );
  for (
    let a = s.indexOf(t.evidence);
    a >= 0;
    a = s.indexOf(t.evidence, a + 1)
  ) {
    let c = 0;
    if (
      i.every((l) => {
        let u = t.evidence.indexOf(l, c);
        if (u >= 0) return ((c = u + l.length), !0);
        let f = o.find(
          (m) =>
            l.startsWith(m.actor) &&
            l.length > m.actor.length &&
            m.bodyStart >= a + c &&
            m.bodyStart < a + t.evidence.length &&
            m.bodyStart + l.length - m.actor.length <= m.bodyEnd &&
            t.evidence.startsWith(l.slice(m.actor.length), m.bodyStart - a),
        );
        return f ? ((c = f.bodyStart - a + l.length - f.actor.length), !0) : !1;
      })
    )
      return r;
  }
}
function Rn(e, t) {
  let n = [];
  for (let s of V(e).split(/[。；;！？!?\n]/)) {
    let r;
    for (let i of ce(s)) {
      if (/如果|假如|倘若|若是/.test(i)) break;
      if (W.test(i) || J.test(i)) {
        r = void 0;
        continue;
      }
      let o = t.filter(
        (a) =>
          le(i, a) ||
          new RegExp(
            `^${M(a)}(?:(?:的)?(?:身体|身子|左手|右手|双手|手(?:已|伸))|指(?:着|向|了)|刚(?:刚)?伸|动作前|原先|此前|先前|目前|现在|现已)`,
          ).test(i),
      );
      (o.length === 1
        ? (r = o[0])
        : (o.length > 1 ||
            (!/^(?:左手|右手|双手|手|身体|身子)/.test(i) &&
              t.some((a) => i.includes(a)))) &&
          (r = void 0),
        r && n.push({ actor: r, text: o.length ? i : r + i }));
    }
  }
  return n;
}
function Xi(e, t, n, s, r) {
  let i = Rn(e, s),
    o = new Map(),
    a = new Set(),
    c = (u, f, m) => {
      let p = u.startsWith(f) ? u.slice(f.length) : u;
      if (/动作前|原先|此前|先前|曾经/.test(p)) return !1;
      let g =
          m.anchor === "local"
            ? "(?:房门|房间|门|屋|室)(?:内|里|外)?"
            : M(m.anchor.slice(6)) + "(?:内|里|中|外)?",
        h =
          m.side === "内"
            ? "(?:进入|走进|进|入)"
            : "(?:离开|走出|跑出|退出|出)";
      return new RegExp(
        `^(?:仍然|依然|目前|此时|现在|仍|一直|尚|还)*(?:尚未|还未|并未|未|没有|还没)(?:完全|真正|实际)?${h}${g}(?=$|也|并|且|但|仍|后)`,
      ).test(p);
    };
  for (let u of i)
    for (let [f, m] of t.regions)
      if (m.actor === u.actor)
        if (c(u.text, u.actor, m)) o.set(f, !0);
        else {
          let p = u.text.replace(
            new RegExp(
              `^${M(u.actor)}(?:目前|此时|现在|现)`,
            ),
            u.actor,
          );
          Bt(ve(p), s, r).targets.get(f)?.side === m.side && o.set(f, !1);
        }
  let d = Fe(n).flatMap((u) => tr(u, s, r));
  for (let u of d.filter((f) => f.anchor === "local" && f.side === "内"))
    for (let f of s.filter(
      (m) => m !== u.actor && (!u.passenger || m === u.passenger),
    )) {
      if (
        !i.some(
          (h) =>
            h.actor === u.actor &&
            new RegExp(
              `^${M(u.actor)}[^，。；]{0,12}?(?:扶住|扶着|带着)${M(f)}[^，。；]{0,12}?(?:正(?:在)?带(?:着)?(?:她|他|${M(f)}))?从(?:门|屋)外(?:往|向)(?:门|屋)内(?:移动|走|行进)`,
            ).test(h.text),
        )
      )
        continue;
      let p = { actor: f, anchor: "local", side: "内" },
        g = !1;
      for (let h of i.filter((y) => y.actor === f))
        c(h.text, f, p)
          ? (g = !0)
          : Bt(ve(h.text), s, r).targets.get(Ue(f, "local"))?.side ===
              "内" && (g = !1);
      g && a.add(`${u.actor}扶送他人入屋`);
    }
  return [
    ...[...o].flatMap(([u, f]) => {
      let m = t.regions.get(u);
      return f && m
        ? [`${m.actor}${m.side === "内" ? "进入" : "离开"}`]
        : [];
    }),
    ...a,
  ];
}
var qe = (e) => `${e.actor}\0${e.prop}`;
function ws(e, t, n) {
  let s =
      e
        .split("的")
        .at(-1)
        ?.replace(/(?:但)?(?:尚未|还未|未|没有|还没).*$/, "")
        .replace(/(?:后|并|且).*$/, "") ?? "",
    r = t.filter(
      (i) => !n.has(i) && (e.includes(i) || (s.length >= 2 && i.endsWith(s))),
    );
  return r.length === 1 ? r[0] : void 0;
}
function Vt(e, t, n, s, r = []) {
  let o = e
      .split(/\r?\n/)
      .map((c) => {
        let d = r.find((l) =>
          new RegExp(
            `^${M(l)}[他她](?:刚|已经|已|伸)`,
          ).test(_(c)),
        );
        return d ? _(c).replace(new RegExp(`^${M(d)}[他她]`), d) : c;
      })
      .join(
        `
`,
      )
      .split(/\r?\n/)
      .map((c) => {
        let d = _(c);
        for (let l of t)
          d = d.replace(
            new RegExp(
              `(${M(l)}(?:的)?(?:左手|右手|双手|手)(?:刚刚|刚|已经|已|正|仍|继续|随后|然后)*伸出(?:了)?)准备(?=(?:去)?(?:接|拿|取))`,
              "g",
            ),
            "$1",
          );
        return d;
      }).join(`
`),
    a = new Map();
  for (let c of Rn(o, t)) {
    let d = c.text.slice(c.actor.length),
      l = d.match(
        /^(?:(?:身体|身子)前倾(?:并|且)?)?(?:刚刚|刚|已经|已|正|仍|继续|随后|然后)*(?:(?:的|把|将)?(?:左手|右手|双手|手)(?:刚刚|刚|已经|已|正|仍|继续)*伸(?:向|到|出(?:了)?(?:去)?(?:接|拿|取|向|朝))|伸(?:出)?(?:左手|右手|双手|手)(?:去)?(?:接|拿|取|向|朝|伸向))([^，。；]+)$/,
      );
    if (!l || W.test(l[1]) || /^(?:未|没有|尚未|还未)/.test(d)) continue;
    let u = ws(l[1], n, s);
    u &&
      !se(l[1], u) &&
      a.set(qe({ actor: c.actor, prop: u }), { actor: c.actor, prop: u });
  }
  return [...a.values()];
}
function As(e, t, n, s) {
  let r = n.source,
    i = Z(r, t);
  return i === void 0
    ? []
    : $s(r, s)
        .filter(
          (o) =>
            s.includes(o.actor) &&
            o.bodyStart >= i &&
            o.bodyStart < i + t.length &&
            e
              .split(/\r?\n/)
              .some(
                (a) =>
                  a.startsWith(o.actor) &&
                  r.startsWith(a.slice(o.actor.length), o.bodyStart),
              ),
        )
        .map((o) => o.actor);
}
function Yi(e, t, n = []) {
  let s = [],
    r = 0;
  for (let i of e)
    for (let o of i.timeline ?? []) {
      let a = K(o.continuityState),
        c = r++;
      if (!a || a.changeAt === "none") continue;
      let d = Te(o, a, t),
        l = d
          ? [
              ...new Set(
                n.flatMap((f) => {
                  let m = Is(o, a, f, t);
                  return m === void 0 ? [] : [m - t.sourceScope.start];
                }),
              ),
            ]
          : [],
        u = d
          ? (Z(t.source, a.evidence) ?? (l.length === 1 ? l[0] : void 0))
          : void 0;
      !d ||
        u === void 0 ||
        s.push({
          shot: i,
          segment: o,
          state: a,
          index: c,
          position: u,
          action: d,
        });
    }
  return s;
}
function Zi(e, t, n, s) {
  return e.flatMap((r) => {
    let i = new Set(s.filter((a) => se(r.action, a))),
      o = Vt(r.action, n, s, i, As(r.action, r.state.evidence, t, n));
    return o.length ? [{ ...r, reaches: o }] : [];
  });
}
function Ke(e, t, n, s, r) {
  return ne(e.shot) !== ne(t) ||
    he(e.state.domain) !== he(n.domain) ||
    (s !== void 0 &&
      e.position > s &&
      /^(?:第[^\n：:]{1,16}[幕场章节]|场景)[^\n]*/m.test(
        r.source.slice(s, e.position),
      ))
    ? !1
    : !/闪回|梦境|入梦|回到现实|切回现实|次日|翌日|第二天/.test(
        e.state.evidence,
      );
}
var Ct = (e) => `${e.actor}\0${e.origin}\0${e.result}`;
function _t(e, t, n, s) {
  let r = [],
    i =
      "(?:身后|身前|身旁|后面|前面|侧面|边|旁|后|前|侧)",
    o =
      "(?:半个(?:身体|身子)|一步|半步|(?:左|右)?手|(?:左|右)?脚|脑袋|身体|身子|头)";
  for (let a of Rn(e, t)) {
    let l = ve(a.text)
      .slice(a.actor.length)
      .replace(/^(?:已经|已|仍然|仍|继续|随后|然后|现已|此时)+/, "")
      .match(
        new RegExp(
          `^从([^，。；]{1,40}?${i})([\一-\鿿]{1,8}?出)(${o})(?=$|后|并|且|继续|仍)`,
        ),
      );
    if (!l) continue;
    let u = l[1],
      f = u.replace(new RegExp(`${i}$`), "").replace(/的$/, ""),
      m = t.filter((g) => f === g),
      p = n.filter((g) => !s.has(g) && new RegExp(`^${te(g)}$`).test(f));
    m.length + p.length === 1 &&
      r.push({ actor: a.actor, origin: u, result: l[3], predicate: l[0] });
  }
  return r;
}
function eo(e, t, n, s, r, i, o, a, c, d, l) {
  if (!a.requireState || !a.sourceActionProofs?.length || a.source === void 0)
    return [];
  let u = new Set(_t(n.start, c, d, l).map(Ct));
  for (let g of o) {
    let h = K(g.segment.continuityState);
    if (h && ne(g.shot) === ne(e) && he(h.domain) === he(n.domain))
      for (let y of _t(h.end, c, d, l)) u.add(Ct(y));
  }
  let f = new Set(_t(r, c, d, l).map(Ct)),
    m = Z(
      a.source,
      n.changeAt === "none" ? (t.dialogue?.trim() ?? "") : n.evidence,
    ),
    p = i.filter((g) => g.index > s && Ke(g, e, n, m, a));
  return _t(n.end, c, d, l).filter(
    (g) =>
      !u.has(Ct(g)) &&
      !f.has(Ct(g)) &&
      p.some((h) =>
        _t(h.action, c, d, new Set(d.filter((y) => se(h.action, y)))).some(
          (y) => y.actor === g.actor && y.predicate === g.predicate,
        ),
      ),
  );
}
var Ut = (e) => `${e.actor}\0${e.predicate}`;
function Ft(e, t) {
  let n = [];
  for (let s of V(e).split(/[。；;！？!?\n]/))
    for (let r of ce(s)) {
      if (/如果|假如|倘若|若是/.test(r)) break;
      let i = ve(r);
      for (let o of t) {
        let a = i.match(
          new RegExp(
            `^(?:随后|然后|此时|紧接着)?${M(o)}([^，。；]{0,16}?)(回头|转头)`,
          ),
        );
        if (
          !a ||
          W.test(a[1]) ||
          J.test(a[1]) ||
          /(?:未|没)(?:曾|能|完全|真正|实际|再次)?$/.test(a[1]) ||
          /希望|想|要求|命令|示意|让|(?:说|表示|声称|承诺)(?:要|会|自己)|(?:要|会|将)$/.test(
            a[1],
          ) ||
          t.some((u) => u !== o && a[1].includes(u))
        )
          continue;
        let c = i.slice(a[0].length),
          d = [
            ...t,
            "门口",
            "门边",
            "窗边",
            "窗外",
          ]
            .sort((u, f) => f.length - u.length)
            .map(M)
            .join("|"),
          l = c.match(
            new RegExp(
              `(?:看向|望向|盯着|盯住|看着|朝向|对着)(${d})$`,
            ),
          );
        n.push({ actor: o, predicate: a[2], ...(l ? { target: l[1] } : {}) });
      }
    }
  return n;
}
function to(e, t, n, s, r, i, o, a, c) {
  if (!a.requireState || !a.sourceActionProofs?.length || a.source === void 0)
    return [];
  let d = Ft(n.end, c);
  if (!d.length) return [];
  let l = new Set(Ft(n.start, c).map(Ut));
  for (let h of o) {
    let y = K(h.segment.continuityState);
    if (y && ne(h.shot) === ne(e) && he(y.domain) === he(n.domain))
      for (let S of Ft(y.end, c)) l.add(Ut(S));
  }
  let u = Ft(r, c),
    f = Z(
      a.source,
      n.changeAt === "none" ? (t.dialogue?.trim() ?? "") : n.evidence,
    ),
    p = i
      .filter((h) => h.index > s && Ke(h, e, n, f, a))
      .flatMap((h) => Ft(h.action, c)),
    g = (h) =>
      u.some((y) =>
        y.actor !== h.actor
          ? !1
          : y.target && h.target
            ? y.target === h.target
            : !(
                !y.target &&
                h.target &&
                p.some((S) => S.actor === h.actor && S.target === h.target)
              ),
      );
  return d.filter(
    (h) => !l.has(Ut(h)) && !g(h) && p.some((y) => Ut(y) === Ut(h)),
  );
}
function Lt(e, t) {
  let n = new Set(),
    s =
      "(?:已经|已|仍然|依然|仍|正|紧紧|用力|突然|猛地|迅速)*",
    r = `(?:(?:攥紧|握紧)(?:了)?(?:拳头|双拳|拳)|(?:双拳|拳头)${s}(?:攥紧|紧握|握紧)|(?:双手|手指|十指)${s}(?:收拢)?握成拳)`,
    i = (o, a) =>
      new RegExp(
        `^(?:随后|然后|此时|紧接着)?${M(a)}${s}${r}(?:了)?(?=$|并|且|后|压着|保持)`,
      ).test(o);
  for (let o of V(e).split(/[。；;！？!?\n]/)) {
    let a;
    for (let c of ce(o)) {
      if (/如果|假如|倘若|若是/.test(c)) break;
      if (W.test(c) || J.test(c)) {
        a = void 0;
        continue;
      }
      let d = t.filter((u) => le(c, u) || i(c, u));
      d.length === 1
        ? (a = d[0])
        : (d.length > 1 ||
            t.some((u) => c.includes(u)) ||
            /^(?:他|她|对方|别人|有人)/.test(c)) &&
          (a = void 0);
      let l = ve(c);
      a && i(d.length ? l : a + l, a) && n.add(a);
    }
  }
  return [...n];
}
function no(e, t, n, s, r, i, o, a, c) {
  if (!a.requireState || !a.sourceActionProofs?.length || a.source === void 0)
    return [];
  let d = Lt(n.end, c);
  if (!d.length) return [];
  let l = new Set(Lt(n.start, c)),
    u = o.at(-1),
    f = u && K(u.segment.continuityState);
  if (u && f && ae(u.shot, f) === ae(e, n))
    for (let h of Lt(f.end, c)) l.add(h);
  let m = new Set(Lt(r, c)),
    p = Z(
      a.source,
      n.changeAt === "none" ? (t.dialogue?.trim() ?? "") : n.evidence,
    ),
    g = new Set(
      i
        .filter((h) => h.index > s && Ke(h, e, n, p, a))
        .flatMap((h) => Lt(h.action, c)),
    );
  return d.filter((h) => !l.has(h) && !m.has(h) && g.has(h));
}
var et = (e) => `${e.actor}\0${e.predicate}\0${e.target}`;
function tt(e, t, n, s, r = !1) {
  let i = [],
    a = [
      ...n.filter((c) => !s.has(c)).map((c) => te(c)),
      "[\一-\鿿]{0,12}?(?:门|窗户|窗|抽屉|盒盖|箱盖)",
    ].join("|");
  for (let c of V(e).split(/[。；;！？!?\n]/))
    for (let d of ce(c)) {
      if (/如果|假如|倘若|若是/.test(d)) break;
      let l = ve(d);
      for (let u of t) {
        if (
          !le(l, u) &&
          !new RegExp(
            `^(?:随后|然后|此时|紧接着)?${M(u)}(?=直接|打开|推开|拉开|开启|现已|刚)`,
          ).test(l)
        )
          continue;
        let f = l.match(
          new RegExp(
            `^(?:随后|然后|此时|紧接着)?${M(u)}([^，。；]{0,40}?)(打开|推开|拉开|开启)(了)?(${a})(?=$|了|后|并|且|随后|然后)`,
          ),
        );
        !f ||
          W.test(f[1]) ||
          J.test(f[1]) ||
          /(?:未|没)(?:曾|能|完全|真正|实际|再次)?$/.test(f[1]) ||
          /希望|想|要求|命令|示意|让|(?:说|表示|声称|承诺)(?:要|会|自己)|(?:要|会|将)$/.test(
            f[1],
          ) ||
          t.some((m) => m !== u && f[1].includes(m)) ||
          /[两三四五六七八九十几数多\d]+(?:扇|道|个|只|件)|这些|那些|另一|别的|某|他|她|其|对方|别人|有人|心门|话匣|未来之门|希望之门/.test(
            f[4],
          ) ||
          se(f[4], f[4]) ||
          (r &&
            !/已经|现已|已|刚刚|刚/.test(f[1]) &&
            !f[3] &&
            !l.slice(f.index + f[0].length).startsWith("了")) ||
          i.push({ actor: u, predicate: f[2], target: f[4] });
      }
    }
  return i;
}
function ro(e, t, n, s, r, i, o, a, c, d, l) {
  if (!a.requireState || !a.sourceActionProofs?.length || a.source === void 0)
    return [];
  let u = tt(n.end, c, d, l, !0);
  if (!u.length) return [];
  let f = new Set(tt(n.start, c, d, l, !0).map(et)),
    m = o.at(-1),
    p = m && K(m.segment.continuityState);
  if (m && p && ne(m.shot) === ne(e) && he(p.domain) === he(n.domain))
    for (let S of tt(p.end, c, d, l, !0)) f.add(et(S));
  let g = new Set(tt(r, c, d, l).map(et)),
    h = Z(
      a.source,
      n.changeAt === "none" ? (t.dialogue?.trim() ?? "") : n.evidence,
    ),
    y = i.filter((S) => S.index > s && Ke(S, e, n, h, a));
  return u.filter(
    (S) =>
      !f.has(et(S)) &&
      !g.has(et(S)) &&
      y.some((E) => tt(E.action, c, d, l).some((w) => et(w) === et(S))),
  );
}
function so(e, t, n, s, r) {
  let i = tt(e, n, s, r),
    o = [];
  for (let c of V(e).split(/[。；;！？!?\n]/)) {
    let d;
    for (let l of ce(c)) {
      if (/如果|假如|倘若|若是/.test(l)) break;
      if (W.test(l) || J.test(l)) {
        d = void 0;
        continue;
      }
      let u = n.filter(
        (f) =>
          le(l, f) ||
          new RegExp(
            `^${M(f)}(?:边|打开|推开|拉开|开启|开门|开窗|关门|关窗|关闭|关上)`,
          ).test(l),
      );
      (u.length === 1
        ? (d = u[0])
        : n.some((f) => l.includes(f)) && (d = void 0),
        o.push(!u.length && d ? d + l : l));
    }
  }
  for (let c of o)
    for (let d of n) {
      let l = c.match(
        new RegExp(
          `^${M(d)}([^，。；]{0,40}?)(打开|推开|拉开|开启|开)(门|窗)(?=$|后|并|且|随后|然后)`,
        ),
      );
      l &&
        !W.test(l[1]) &&
        !J.test(l[1]) &&
        !/伸手|试|去接|想|要|会|将|让|要求|命令|示意/.test(l[1]) &&
        !/(?:未|没|不)(?:曾|能|完全|真正|实际|再次)?$|没有|并未|尚未|还未|还没|未能|不能|不得|不会|不要/.test(
          l[1],
        ) &&
        !n.some((u) => u !== d && l[1].includes(u)) &&
        i.push({ actor: d, predicate: l[2], target: l[3] });
    }
  let a = new Set();
  for (let c of i) {
    if (
      se(e + t, c.target) ||
      /两扇|两道|另一扇|另一只|另一个|多扇|多只/.test(e + t)
    )
      continue;
    let d =
        c.target === "门"
          ? "(?:门扇|房门|门)"
          : c.target === "窗" || c.target === "窗户"
            ? "(?:窗户|窗)"
            : M(c.target),
      l = o,
      u = l.findIndex((p) => p.includes(c.predicate + c.target));
    if (
      l.slice(Math.max(0, u)).some((p, g) => {
        let h = p.match(
            new RegExp(
              `(?:关闭|关上|关)(?:了)?${d}|${d}(?:随后|然后|又|再|重新|已经|已)?(?:关闭|关上)`,
            ),
          ),
          y = h ? p.slice(0, h.index) : "";
        return !!(
          h &&
          (g > 0 || (h.index ?? 0) > p.indexOf(c.predicate + c.target)) &&
          !/(?:未|没|不)(?:曾|能|完全|真正|实际|再次)?$|没有|并未|尚未|还未|还没|未能|不能|不得|不会|不要|(?:想|要|会|将)$/.test(
            y,
          ) &&
          (n.some(
            (S) =>
              le(p, S) ||
              new RegExp(
                `^${M(S)}(?:关闭|关上|关门|关窗)`,
              ).test(p),
          ) ||
            new RegExp(`^${d}`).test(p))
        );
      })
    )
      continue;
    let m = !1;
    for (let p of V(t).split(/[。；;！？!?\n]/))
      for (let g of ce(p)) {
        if (/如果|假如|倘若|若是/.test(g)) break;
        if (
          W.test(g) ||
          J.test(g) ||
          /原先|此前|曾经|过去|之前|当时|另一|其他|别的|镜头|画面/.test(g)
        )
          continue;
        let h = g.match(
            new RegExp(
              `^${d}(?:仍然|依然|已经|保持|仍|正|已)?(?:关闭|关着|关上|是关闭|(?:尚未|还未|并未|未|还没|没有)(?:完全)?(?:打开|推开|拉开|开启))`,
            ),
          ),
          y = g.match(
            new RegExp(
              `^${M(c.actor)}(?:仍然|仍)?(?:尚未|还未|并未|未|还没|没有)(?:完全)?(?:打开|推开|拉开|开启)${d}(?=$|并|且|后)`,
            ),
          );
        ((h || y) && (m = !0),
          new RegExp(
            `^(?:现在|如今|此时)?${d}(?:已经|现已|已|刚刚|刚)?(?:打开|推开|拉开|开启)`,
          ).test(g) && (m = !1));
      }
    m && a.add(c.target);
  }
  return [...a];
}
function io(e, t, n, s, r, i) {
  return Vt(e, n, s, r, i).some((o) => qe(o) === qe(t))
    ? !0
    : Rn(e, n).some(
        (o) =>
          o.actor === t.actor &&
          ws(o.text, s, r) === t.prop &&
          !fe.test(o.text) &&
          /指(?:着|向|了)|伸(?:手|出)|(?:左手|右手|双手)|用手|扶(?:着|住)|接(?:过|住)|拿(?:起|过|着)|触|碰/.test(
            o.text,
          ),
      );
}
function oo(e, t, n, s, r, i, o, a, c, d, l) {
  if (!a.requireState || !a.sourceActionProofs?.length || a.source === void 0)
    return [];
  let u = new Set(Vt(n.start, c, d, l).map(qe));
  for (let p of o) {
    let g = K(p.continuityState);
    if (g && he(g.domain) === he(n.domain))
      for (let h of Vt(g.end, c, d, l)) u.add(qe(h));
  }
  let f = Z(
      a.source,
      n.changeAt === "none" ? (t.dialogue?.trim() ?? "") : n.evidence,
    ),
    m = i.filter((p) => p.index > s && Ke(p, e, n, f, a));
  return Vt(n.end, c, d, l).filter((p) =>
    u.has(qe(p)) || (r && io(r, p, c, d, l, As(r, n.evidence, a, c)))
      ? !1
      : m.some((g) => g.reaches.some((h) => qe(h) === qe(p))),
  );
}
function ks(e, t, n, s) {
  let r = n.source,
    i = (n.sourceCues ?? [])
      .flatMap((p) => {
        let g = Z(r, p.text);
        return g === void 0
          ? []
          : [{ ...p, position: g, end: g + p.text.length }];
      })
      .sort((p, g) => p.position - g.position),
    o = ys.test(_(t.action));
  if (
    !o &&
    /讲话时|说话时|说到|讲到|一边|同时|中途|中间|前半|第一句|第二句|第三句|某句/.test(
      t.action,
    )
  )
    return null;
  let a = e.dialogue?.trim();
  if (a) {
    let p = i.filter(
      (S) =>
        S.text.includes(a) &&
        (!e.speaker || !S.speaker || S.speaker === e.speaker),
    );
    if (p.length !== 1) return null;
    let g = p[0],
      h = Z(g.text, a);
    if (h === void 0) {
      let S = s
        .filter(
          (E) =>
            E.dialogue?.trim() &&
            (!E.speaker || !g.speaker || E.speaker === g.speaker) &&
            g.text.includes(E.dialogue.trim()),
        )
        .map((E) => E.dialogue.trim())
        .join("");
      g.text.startsWith(S) &&
        g.text.slice(S.length, S.length + a.length) === a &&
        (h = S.length);
    }
    if (h === void 0) return null;
    let y;
    if (
      t.stage.end <= g.position &&
      rs(r.slice(t.stage.end, g.position), g.speaker)
    )
      y = o ? "end" : "start";
    else if (
      t.stage.start >= g.end &&
      rs(r.slice(g.end, t.stage.start), g.speaker)
    )
      y = "end";
    else return null;
    return {
      phase: y,
      atCueBoundary: y === "start" ? h === 0 : h + a.length === g.text.length,
    };
  }
  let c = i.filter((p) => p.end <= t.stage.start).at(-1),
    d = i.find((p) => p.position >= t.stage.end),
    l = (p) =>
      p
        ? s
            .filter(
              (g) =>
                g.dialogue?.trim() &&
                (!g.speaker || !p.speaker || g.speaker === p.speaker) &&
                p.text.includes(g.dialogue.trim()),
            )
            .map((g) => g.dialogue.trim())
        : [],
    u = (p) => !p || l(p).some((g) => g === p.text) || l(p).join("") === p.text;
  if (o && !d) return null;
  let f = o ? d : c,
    m = o ? i.find((p) => p.position >= d.end) : d;
  return {
    phase:
      e.continuityState && K(e.continuityState)?.changeAt === "end"
        ? "end"
        : "start",
    atCueBoundary: u(f) && (!m || !l(m).length),
  };
}
function ne(e) {
  return e.sceneName?.trim() || e.structuredPrompt?.scenes?.[0]?.trim() || "";
}
function ht(e) {
  return /现实/.test(e.domain) && !/闪回|梦境/.test(e.domain);
}
function ao(e, t, n) {
  let s = e.sourceScope,
    r = !!(
      e.requireState &&
      s &&
      e.source !== void 0 &&
      Number.isInteger(s.start) &&
      Number.isInteger(s.end) &&
      s.start >= 0 &&
      s.end <= s.source.length &&
      s.start <= s.end &&
      e.source === s.source.slice(s.start, s.end)
    ),
    i = r ? s.source : "",
    o = ot(i, t),
    a = [...i.matchAll(/^(?:第[^\n：:]{1,12}幕|场景)\s*[：:][^\n]+/gm)].map(
      (I) => ({
        name: I[0].replace(/^[^：:]+[：:]\s*/, "").trim(),
        start: I.index,
        end: I.index + I[0].length,
      }),
    ),
    c = (I) => {
      let x = _(I).match(/^(.{2,})(入户门口|门口|客厅)$/);
      if (
        !(
          !x ||
          /^(?:公寓|住宅|房子|房屋|楼房|大楼|室内|住所|某公寓|某住宅)$/.test(
            x[1],
          ) ||
          /另一|别的|其他/.test(x[1])
        )
      )
        return {
          place: x[1],
          role: x[2] === "客厅" ? "interior" : "threshold",
          scene: I,
        };
    },
    d = a.flatMap((I, x) => {
      let k = c(I.name),
        R = a[x + 1],
        P = R && c(R.name);
      if (
        !k ||
        !P ||
        k.role !== "threshold" ||
        P.role !== "interior" ||
        k.place !== P.place ||
        a.filter((A) => A.name === I.name).length !== 1 ||
        a.filter((A) => A.name === R.name).length !== 1
      )
        return [];
      let T = a[x + 2]?.start ?? i.length;
      return /另一扇门|另一道门|别的门|其他门|卧室门|厨房门|卫生间门|阳台门|侧门|后门/.test(
        V(i.slice(I.start, T)),
      )
        ? []
        : [
            {
              place: k.place,
              threshold: I.name,
              interior: R.name,
              start: I.start,
              entryStart: I.end,
              entryEnd: R.end,
              end: T,
            },
          ];
    }),
    l =
      /次日|翌日|第二天|隔天|隔日|翌晨|天亮|天黑|夜幕|黎明|清晨|早上|上午|中午|下午|白天|日间|夜晚|夜间|夜里|晚上|深夜|午夜|傍晚|黄昏|闪回|回忆|梦境|梦中|入梦|醒来|回到现实|切回现实|换场|转场|20\d{2}[年/-]|(?:[一二两三四五六七八九十百\d]+|几|数|多)(?:分钟|小时|天|周|月|年)(?:后|过去|过后)/,
    u = new RegExp(`^(?:${l.source})`),
    f = (I) =>
      Ee(V(I)).some((x) => !W.test(x) && !J.test(x) && !xn(x, t) && u.test(x)),
    m = [...i.matchAll(/^[^\n]+/gm)]
      .filter(
        (I) =>
          !/[：:]/.test(I[0]) &&
          !o.some((x) => I.index >= x.start && I.index < x.end) &&
          f(I[0]),
      )
      .map((I) => I.index),
    p,
    g = new Set(),
    h = 0,
    y = () => {
      p = void 0;
    },
    S = (I, x) => he(x.domain.replace(I, "")),
    E = (I) =>
      n.filter((x) => x.endsWith("门")).length > 1 ||
      se(I, "门") ||
      /另一扇门|另一道门|别的门|其他门|卧室门|厨房门|卫生间门|阳台门|侧门|后门/.test(
        V(I),
      ),
    w = (I, x) => {
      let k = bs(I, i, h, t);
      if (k) return ((h = k.end), k.position);
      if (x.changeAt !== "none" && I.verifiedSourceAction && x.evidence) {
        let R = o.find(
          (P) =>
            P.body.trim() === x.evidence.trim() &&
            `${P.actor ?? ""}${P.body}` === I.verifiedSourceAction &&
            P.bodyStart >= h,
        );
        if (R) return ((h = R.bodyEnd), R.bodyStart);
      }
      return r ? Math.max(h, s.start) : void 0;
    };
  return {
    before: (I, x, k) => {
      if (!r || !ht(k)) {
        y();
        return;
      }
      let R = ne(I),
        P = c(R),
        T = P && d.find((N) => N.place === P.place),
        A = w(x, k);
      if (!P || !T || A === void 0) {
        y();
        return;
      }
      if (
        E(
          [k.start, k.end, x.action ?? ""].join(`
`),
        )
      ) {
        let N = p?.connected || g.has(JSON.stringify([R, S(R, k)]));
        return (y(), N ? new Map() : void 0);
      }
      p &&
        (p.place !== P.place ||
          p.world !== S(R, k) ||
          !Ps(p.state, k) ||
          a.some(
            (N) => N.start > p.position && N.start <= A && l.test(N.name),
          ) ||
          o.some(
            (N) => N.bodyStart > p.position && N.bodyStart <= A && f(N.body),
          ) ||
          m.some((N) => N > p.position && N <= A)) &&
        y();
      let v =
        k.changeAt !== "none" &&
        o.find(
          (N) =>
            N.start >= T.entryStart &&
            N.end <= T.entryEnd &&
            N.body.trim() === k.evidence.trim() &&
            `${N.actor ?? ""}${N.body}` === x.verifiedSourceAction &&
            N.actor &&
            Le(`${N.actor}${N.body}`, t).some(
              (C) =>
                C.startsWith(N.actor) &&
                /进屋|进门|进入(?:客厅|屋|房间)|走进(?:客厅|屋|房间)|扶[^，。；]{0,30}进屋/.test(
                  C,
                ),
            ),
        );
      p &&
        p.scene !== R &&
        (p.scene === T.threshold &&
        R === T.interior &&
        (v || (p.entryCompletedAt !== void 0 && A >= p.entryCompletedAt))
          ? ((p.connected = !0), g.add(JSON.stringify([R, S(R, k)])))
          : y());
      let D = !p && g.has(JSON.stringify([R, S(R, k)]));
      return (
        p ||
          (p = {
            place: P.place,
            world: S(R, k),
            scene: R,
            state: k,
            connected: !1,
            position: A,
          }),
        R === T.threshold && v && (p.entryCompletedAt = v.end),
        (p.scene = R),
        (p.state = k),
        (p.position = A),
        p.extent ? new Map([["local", p.extent]]) : D ? new Map() : void 0
      );
    },
    after: (I) => {
      p && (p.extent = I.doors.get("local"));
    },
    clear: y,
  };
}
function Ts(e, t) {
  if (t === void 0) return e;
  let n = ke(void 0, e ?? gt(), new Set());
  t.size || n.doors.clear();
  for (let [s, r] of t) n.doors.set(s, r);
  return n;
}
function Ps(e, t) {
  if (!ht(e) || !ht(t)) return !1;
  let n = (d) =>
      [...new Set(d.match(/\bD\d+\b|(?:时段|返回)\d+/gi) ?? [])]
        .map((l) => l.toUpperCase())
        .sort(),
    s = n(_(e.domain)),
    r = n(_(t.domain));
  if (!s.length || !r.length || JSON.stringify(s) !== JSON.stringify(r))
    return !1;
  let i = (d) =>
    [
      ...new Set(
        d.match(
          /20\d{2}(?:年(?:\d{1,2}月(?:\d{1,2}日)?)?|[-/]\d{1,2}[-/]\d{1,2})|\d{1,2}月\d{1,2}日/g,
        ) ?? [],
      ),
    ].sort();
  if (JSON.stringify(i(e.domain)) !== JSON.stringify(i(t.domain))) return !1;
  let o = (d) => [
      ...new Set(
        [
          /白天|日间|白昼|清晨|早上|上午|中午|下午/.test(d) ? "day" : "",
          /夜晚|夜间|夜里|晚上|深夜|午夜/.test(d) ? "night" : "",
          /傍晚|黄昏/.test(d) ? "dusk" : "",
        ].filter(Boolean),
      ),
    ],
    a = o(e.domain),
    c = o(t.domain);
  return (
    a.length <= 1 && c.length <= 1 && !(a.length && c.length && a[0] !== c[0])
  );
}
function Gt(e, t, n, s, r, i) {
  if (
    !r.requireState ||
    r.source === void 0 ||
    !ne(t) ||
    ne(e.shot) !== ne(t) ||
    !Ps(e.state, s)
  )
    return !1;
  let o = r.source.replace(
      /\r\n/g,
      `
`,
    ),
    a = (r.precedingSource ?? "").replace(
      /\r\n/g,
      `
`,
    ),
    c = (h, y, S, E) => {
      let w = [h.dialogue?.trim(), y.changeAt !== "none" ? y.evidence : void 0];
      for (let b of w) {
        if (!b) continue;
        let $ = b.replace(
            /\r\n/g,
            `
`,
          ),
          I = Z(S, $);
        if (I !== void 0) return E === "start" ? I : I + $.length;
      }
    },
    d = c(n, s, o, "start");
  if (d === void 0) return !1;
  let l = a + o,
    u = a.length + d,
    f = c(e.segment, e.state, l.slice(0, u), "end");
  if (f === void 0 || f > u) return !1;
  let m =
      /闪回|回忆|梦境|梦中|入梦|醒来|回到现实|切回现实|换场|转场|次日|翌日|第二天|隔天|隔日|翌晨|天亮|天黑|夜幕|黎明|清晨|早上|上午|中午|下午|白天|日间|夜晚|夜间|夜里|晚上|深夜|午夜|傍晚|黄昏|20\d{2}[年/-]|(?:[一二两三四五六七八九十百\d]+|几|数|多)(?:分钟|小时|天|周|月|年)(?:后|过去|过后)/,
    p = ot(l, i).filter((h) => h.end > f && h.start <= u);
  if (p.some((h) => m.test(V(h.body)))) return !1;
  let g = l.slice(f, u);
  for (let h of [...p].reverse()) {
    let y = Math.max(f, h.start) - f,
      S = Math.min(u, h.end) - f;
    g = g.slice(0, y) + g.slice(S);
  }
  for (let h of i) g = g.replace(new RegExp(M(h), "g"), "");
  return !g.replace(/[\s\p{P}]/gu, "");
}
function co(e, t, n, s, r, i) {
  if (!r.requireState || !ne(e) || !ht(n) || r.source === void 0) return !1;
  let o = r.source,
    a = Z(o, n.evidence || t.dialogue?.trim() || "");
  if (a === void 0) return !1;
  let d = [
      ...o.slice(0, a + 1).matchAll(/^(?:第[^\n：:]{1,12}幕|场景)[^\n]*/gm),
    ].at(-1),
    l = ot(o, i).find((h) => a >= h.start && a < h.end),
    u = /回到现实|回归现实|回忆结束|闪回结束|切回现实/,
    f = [d?.[0] ?? "", l?.body ?? ""].join(`
`);
  if (
    !u.test(f) ||
    /次日|翌日|第二天|隔日|翌晨|几天后|多年后|另一年|20\d{2}[年/-]/.test(f)
  )
    return !1;
  let m = (h) =>
      /白天|日间/.test(h)
        ? "day"
        : /夜晚|夜间|夜里|晚上|深夜/.test(h)
          ? "night"
          : "",
    p = m(s.domain),
    g = m(n.domain + f);
  return !(p && g && p !== g);
}
function uo(e, t, n) {
  let s = n.source,
    r = e.dialogue?.trim(),
    i = t.evidence;
  if (s === void 0 || !r || !i || !n.sourceCues?.length) return null;
  let o = Z(s, i);
  if (o === void 0) return null;
  let a = V(i);
  if (W.test(a) || fe.test(a) || J.test(a)) return null;
  let c = n.sourceCues.filter(
    (h) =>
      h.text.includes(r) &&
      (!e.speaker || !h.speaker || h.speaker === e.speaker),
  );
  if (c.length !== 1) return null;
  let d = c[0],
    l = Z(s, d.text),
    u = Z(d.text, r);
  if (l === void 0 || u === void 0) return null;
  let f = _(a),
    m =
      /(?:说完|讲完)(?:最后(?:一|这)?句|最后这一句|本句|这一句|这句话|本段|这一段|整段|全部台词|这段话)?(?:之)?后|(?:最后(?:一|这)?句|最后这一句|本句|这一句|这句话|本段|这一段|整段|全部台词|这段话)(?:结束|说完|讲完)(?:之)?后/.test(
        f,
      );
  if (
    !m &&
    /讲话时|说话时|说到|讲到|一边|同时|中途|中间|前半|第一句|第二句|第三句|某句/.test(
      f,
    )
  )
    return null;
  let p = (h) => {
      let y = h.replace(/[\s（）()：:。；;，,.！？!?]/g, "");
      return !y || !!(d.speaker && y === d.speaker);
    },
    g;
  if (m) g = "end";
  else if (o + i.length <= l && p(s.slice(o + i.length, l))) g = "start";
  else if (o >= l + d.text.length && p(s.slice(l + d.text.length, o)))
    g = "end";
  else return null;
  return {
    phase: g,
    atCueBoundary: g === "start" ? u === 0 : u + r.length === d.text.length,
  };
}
function Ie(e, t, n) {
  return [
    ...new Set(
      (n ?? e.flatMap((s) => s.structuredPrompt?.[t] ?? []))
        .map((s) => s.trim())
        .filter(Boolean),
    ),
  ].sort((s, r) => r.length - s.length);
}
function lo(e, t) {
  let n = new Set();
  if (!e.source) return n;
  let s = (e.sourceActionProofs ?? []).flatMap((r) => {
    if (
      !r.evidence ||
      r.action !== r.evidence ||
      !e.source.includes(r.evidence)
    )
      return [];
    let i = _(V(r.action)),
      o = t.find((c) => i.startsWith(c + "（") || i.startsWith(c + "("));
    if (!o) return [];
    let a = i.slice(o.length).match(/^[（(]([\s\S]*)[）)][。.]?$/)?.[1];
    return a && !W.test(a) ? [{ actor: o, body: a }] : [];
  });
  if (
    s.some(({ body: r }) =>
      /(?:同一部|唯一|共用)[^，。；]{0,10}手机|手机[^，。；]{0,12}(?:递|交给|塞给|借给|抢|交还)|(?:递|交给|塞给|借给|抢|交还)[^，。；]{0,12}手机/.test(
        r,
      ),
    )
  )
    return n;
  for (let r of s)
    if (
      (ce(r.body)
        .filter(
          (o) =>
            !fe.test(o) &&
            !J.test(o) &&
            !t.some((a) => a !== r.actor && o.includes(a)),
        )
        .some((o) =>
          /(?:掏(?:出)?|拿出自己的|拿起自己的)(?:一部|自己的)?手机(?!支架)/.test(
            o,
          ),
        ) && n.add(r.actor),
      !!/手机(?!支架)/.test(r.body))
    )
      for (let o of t.filter((a) => a !== r.actor)) {
        let a = new RegExp(
          `(?:拨通|拨打)(?:了)?${M(o)}(?:的)?电话`,
        );
        ce(r.body).some((c) => a.test(c) && !fe.test(c) && !J.test(c)) &&
          s.some(
            (c) =>
              c.actor === o &&
              /^(?:电话(?:里|中|那头)|接(?:起|听|通)(?:了)?(?:电话|手机))/.test(
                c.body,
              ),
          ) &&
          (n.add(r.actor), n.add(o));
      }
  return n;
}
function ss(e, t) {
  return (
    e.prop === "手机" &&
    e.fromProp?.kind === "holder" &&
    e.toProp?.kind === "holder" &&
    e.fromProp.value !== e.toProp.value &&
    t.has(e.fromProp.value) &&
    t.has(e.toProp.value)
  );
}
function rt(e, t, n, s) {
  let r = new Map(),
    i = new Map(),
    o = new Map(),
    a = new Map(),
    c = s.source === void 0 ? void 0 : (s.precedingSource ?? "") + s.source,
    d =
      s.sourceScope && c !== void 0 && s.sourceScope.source.startsWith(c)
        ? { source: s.sourceScope.source, start: 0, end: c.length }
        : s.sourceScope,
    l = { ...s, source: c, precedingSource: void 0, sourceScope: d },
    u = ao(l, t, n),
    f = ar(s, t),
    m = new Set(),
    p = new Map(),
    g,
    h = (y, S, E) => {
      let w = ae(y, S),
        b = new Set(r.get(w));
      for (let $ of n) se(E, $) && b.add($);
      return (r.set(w, b), b);
    };
  for (let y of e) {
    if (!y.timeline?.length) {
      u.clear();
      for (let S of o.values()) S.doors.clear();
      continue;
    }
    for (let S of y.timeline) {
      let E = K(S.continuityState);
      if (!E) {
        (i.clear(), a.clear(), o.clear(), u.clear());
        continue;
      }
      let w = h(
          y,
          E,
          [E.start, E.end, E.evidence, S.action ?? ""].join(`
`),
        ),
        b = ae(y, E),
        $ = a.get(ne(y)),
        I = $ && Gt($, y, S, E, l, t) ? $ : void 0,
        x = new Map();
      for (let A of new Set(f.map((v) => v.source))) {
        let v = l.sourceScope;
        if (v?.source !== A || c !== A.slice(v.start, v.end)) continue;
        let D = bs(S, c, p.get(A) ?? 0, t);
        if (D) {
          p.set(A, D.end);
          for (let N of f.filter((C) => C.source === A))
            x.set(nt(N), v.start + D.position);
        }
      }
      let k = xs(
          Ts(o.get(I ? ae(I.shot, I.state) : b), u.before(y, S, E)),
          y,
          S,
          E,
          g,
          l,
          f,
          m,
          !1,
          x,
        ),
        R = ke(k, oe(E.start, t, n, w, y.sceneName, "start", k?.regions), w),
        P = oe(E.end, t, n, w, y.sceneName, void 0, R.regions),
        T = Te(S, E, s);
      (o.set(
        b,
        E.changeAt === "none"
          ? ke(R, P, w)
          : hs(R, P, T ?? S.verifiedSourceAction, t, n, w, !!T, y.sceneName),
      ),
        u.after(o.get(b)),
        i.set(b, { shot: y, segment: S, state: E }),
        ht(E) && a.set(ne(y), { shot: y, segment: S, state: E }),
        (g = S));
    }
  }
  return {
    lastByDomain: i,
    lastFactsByDomain: o,
    lastRealityByScene: a,
    rememberAmbiguity: h,
    setupEntered: m,
    doorLineage: u,
  };
}
function $n(e, t = {}) {
  let n = [...(t.previous ?? []), ...e],
    s = Ie(n, "characters", t.characters),
    r = Ie(n, "props", t.props),
    i = [],
    o = lo(t, s),
    a = t.requireState && t.source !== void 0 ? zi(t.source, s) : [],
    c = new Set(r.filter((I) => a.some((x) => se(x, I)))),
    d = new Map(a.flatMap((I) => pt(I, s, r, c)).map((I) => [I.key, I])),
    l = ar(t, s),
    u = Yi(e, t, l),
    f = Zi(u, t, s, r),
    m = 0,
    p = [],
    g = (t.previous ?? []).flatMap((I) => [...(I.timeline ?? [])]),
    h = (t.previous ?? []).flatMap((I) =>
      (I.timeline ?? []).map((x) => ({ shot: I, segment: x })),
    ),
    {
      lastByDomain: y,
      lastFactsByDomain: S,
      lastRealityByScene: E,
      rememberAmbiguity: w,
      setupEntered: b,
      doorLineage: $,
    } = rt(t.previous ?? [], s, r, t);
  for (let [I, x] of e.entries())
    for (let [k, R] of (x.timeline ?? []).entries()) {
      let P = m++,
        T = (O, ue, j) =>
          i.push({
            code: O,
            shotIndex: I,
            segmentIndex: k,
            issue: ue,
            suggestion: j,
          }),
        A = K(R.continuityState);
      if (!A) {
        (A === null
          ? T(
              "invalid-state",
              "起止状态格式无效或超过允许长度",
              "填写有效且具体的 start、end、domain、changeAt 和原文 evidence",
            )
          : t.requireState &&
            T(
              "missing-state",
              "缺少本段明确的开始状态和结束状态",
              "填写 continuityState，未知事实省略，不推测人物或道具状态",
            ),
          y.clear(),
          E.clear(),
          S.clear(),
          $.clear(),
          g.push(R));
        continue;
      }
      A.evidence &&
        t.source !== void 0 &&
        !t.source.includes(A.evidence) &&
        T(
          "source-evidence",
          "状态依据 evidence 不是原文中的完整连续片段",
          "从本段原文复制证据，保留标点和文字，不得编写或改述",
        );
      let v = R.action ?? "",
        D = Te(R, A, t),
        N = Rs(A, t, s),
        C = N?.motion ? ks(R, N, t, g) : null,
        Y = !!(
          D ||
          (N?.motion &&
            (A.changeAt === "none" ||
              (C?.atCueBoundary &&
                (!R.dialogue?.trim() || C.phase === A.changeAt))))
        ),
        q = D ?? N?.action,
        F = Y && R.verifiedSourceAction === q && A.changeAt !== "none" ? q : "";
      t.requireState &&
        t.source !== void 0 &&
        R.verifiedSourceAction !== void 0 &&
        (!Y || R.verifiedSourceAction !== q) &&
        T(
          "source-evidence",
          "verifiedSourceAction 不是当前原文及阶段重新验证的动作片段",
          "重新按本批完整舞台指示、exact evidence 和对白首末位置绑定动作，不信任模型或旧缓存伪造的动作字段",
        );
      let Be = F
          ? `${v}
${F}`
          : v,
        be = t.source === void 0 ? void 0 : Z(t.source, A.evidence),
        de =
          D && F === D
            ? rr(F, v, A, {
                characters: s,
                props: r,
                futureSourceActions: u
                  .filter((O) => O.index > P && Ke(O, x, A, be, t))
                  .map((O) => O.action),
              })
            : void 0,
        Re = de?.action;
      if (
        t.requireState &&
        t.source !== void 0 &&
        A.changeAt !== "none" &&
        !F &&
        A.evidence &&
        Zn(v) &&
        yn(A.start) !== yn(A.end)
      ) {
        let O = Z(t.source, A.evidence);
        O !== void 0 &&
          t.sourceCues?.some((j) => {
            let pe = Z(t.source, j.text);
            return (
              pe !== void 0 &&
              O >= pe &&
              O + A.evidence.length <= pe + j.text.length
            );
          }) &&
          T(
            "source-evidence",
            "对白片段不能证明当前新增的身体动作或出入变化",
            "使用当前原文支持该阶段的舞台动作证据；“慢走”等台词不能授权提前离开，不得把后续动作移入当前段",
          );
      }
      let je = ae(x, A),
        Ge = E.get(ne(x)),
        U =
          (Ge && Gt(Ge, x, R, A, t, s) ? Ge : void 0) ??
          y.get(je) ??
          (Ge && co(x, R, A, Ge.state, t, s) ? Ge : void 0),
        G = [U?.state.end ?? "", A.start, A.end, v, A.evidence].join(`
`),
        B = w(x, A, G),
        H = xs(
          Ts(
            U
              ? ke(
                  void 0,
                  S.get(ae(U.shot, U.state)) ??
                    oe(U.state.end, s, r, B, U.shot.sceneName),
                  B,
                )
              : void 0,
            $.before(x, R, A),
          ),
          x,
          R,
          A,
          g.at(-1),
          t,
          l,
          b,
          P === 0,
        ),
        $e = oe(A.start, s, r, B, x.sceneName, "start", H?.regions),
        He = oe(
          A.end,
          s,
          r,
          B,
          x.sceneName,
          void 0,
          new Map([...(H?.regions ?? []), ...$e.regions]),
        ),
        De = ke(H, $e, B),
        an = F.includes("放回") ? gs(A, H, s, r) : A,
        Gr = an !== A && D ? Qn(D, A, s, r, H) : void 0,
        Di =
          Gr &&
          Xn(
            x,
            R,
            A,
            Gr,
            t,
            s,
            r,
            h
              .slice((t.previous ?? []).flatMap((O) => O.timeline ?? []).length)
              .map((O) => ({ ...O.shot, timeline: [O.segment] })),
            !i.some(
              (O) =>
                O.shotIndex < I || (O.shotIndex === I && O.segmentIndex < k),
            ),
          ),
        Hr =
          D && F === D
            ? bn(F, v, Di ? an : A, {
                characters: s,
                props: r,
                futureSourceActions: u
                  .filter((O) => O.index > P && Ke(O, x, A, be, t))
                  .map((O) => O.action),
              })
            : void 0;
      if (t.requireState && t.source !== void 0) {
        let O = F ? nr(F, s, r, B) : new Map(),
          ue = F ? We(F, s, r, B, x.sceneName).facts.containments : new Map();
        for (let [j, pe] of O) ue.has(j) || ue.set(j, pe);
        for (let [j, pe] of [
          ["start", $e],
          ["end", He],
        ])
          for (let [L, ee] of pe.containments) {
            if (ee.side !== "inside") continue;
            let ye = H?.containments.get(L),
              Ce = (j === "start" ? O : ue).get(L);
            (ye?.container === ee.container && ye.side === "inside") ||
              (Ce?.container === ee.container && Ce.side === "inside") ||
              Hr ||
              T(
                "source-evidence",
                `${L}首次被写在${ee.container}内，但当前原文或已确认历史未证明该容器内容`,
                "不要从资产用途、普通对白或“随袋/手持袋”等关系臆造容器内容；未知内含保持未知。明确原文静态内含或当前已验证的放入、取出前提及合法放回可建立该关系，不能后台编取出动作来修补早先猜测",
              );
          }
      }
      for (let O of l) {
        let ue = Yn(R, A, O, t),
          j = t.sourceScope,
          pe =
            j?.source === O.source &&
            Number.isInteger(j.start) &&
            Number.isInteger(j.end) &&
            j.start >= 0 &&
            j.end <= j.source.length &&
            j.start <= j.end &&
            t.source === j.source.slice(j.start, j.end),
          L =
            pe &&
            j.start >= O.headingStart &&
            j.end > O.headingEnd &&
            j.end <= O.riseStart,
          ee =
            P === 0 &&
            pe &&
            j.start <= O.headingStart &&
            j.end > O.headingEnd &&
            !j.source.slice(j.start, O.headingStart).trim(),
          ye = pe
            ? u.find(
                (we) =>
                  we.position + j.start <= O.riseStart &&
                  we.position + j.start + we.state.evidence.length >=
                    O.riseEnd &&
                  Ke(we, x, A, be, t),
              )
            : void 0,
          Ce =
            ye &&
            P < ye.index &&
            b.has(nt(O)) &&
            !l.some(
              (we) =>
                we.source === O.source &&
                we.headingStart > O.headingStart &&
                b.has(nt(we)),
            );
        _(ne(x)) === _(O.sceneName) &&
          ((ue !== void 0 && ue >= O.headingEnd && ue < O.riseStart) ||
            L ||
            (ee && ue === void 0) ||
            Ce) &&
          ($e.postures.get(O.actor) === "站" ||
            He.postures.get(O.actor) === "站") &&
          T(
            "action-state",
            `${O.actor}在本幕原文明确起身前已被写成站立，破坏新幕起身的低位前提`,
            "回看本幕首个候选的摆位，保持原文起身所需低位或诚实未知；新幕许可仅解除该人物上一幕姿态，不允许同幕先站立再无动作改坐，更不能把起身执行提前",
          );
      }
      if (H) {
        for (let O of Ot(H, $e).filter((ue) => !ss(ue, o)))
          T(
            "state-change",
            `${O.label}在同一叙事域再次出现时从“${O.before}”跳为“${O.after}”`,
            "本段 start 是动作发生前的状态，必须承接该场景及叙事域上次实际结束状态；本段起身、递物或进出只能改变本段 end，不能回填 start；真实新时段需明确不同 domain",
          );
        H.doors.get("local") === "closed" &&
          Hn(A.start, r, s) &&
          T(
            "state-change",
            "已确认关闭的同门在当前 start 被写成打开，不能用省略具体开度重置关闭事实",
            "承接真实门前态；当前开门阶段只能改变 end，普通 opened 描述不证明全开但已肯定不是关闭",
          );
      }
      for (let O of oo(
        x,
        R,
        A,
        P,
        A.changeAt !== "none" ? (D ?? "") : "",
        f,
        g,
        t,
        s,
        r,
        B,
      ))
        T(
          "source-phase",
          `${O.actor}在本段 end 已伸手朝向${O.prop}，但这一明确目标动作属于本批后续原文阶段`,
          "本段只完成当前已验证的原文事件，尚未执行的定向伸手保持未发生；下一阶段再按原文完成，半步调度、注视或省略手势不等同于执行该目标动作",
        );
      for (let O of eo(
        x,
        R,
        A,
        P,
        A.changeAt !== "none" ? (D ?? "") : "",
        u,
        h,
        t,
        s,
        r,
        B,
      ))
        T(
          "source-phase",
          `${O.actor}在本段 end 已执行“${O.predicate}”，但该明确空间动作属于本批后续原文阶段`,
          "当前快照只写已执行的原文事件；下一阶段的明确身体或位置变化不得在前段结尾提前完成。原样保留对白和动作，在其真实阶段承接起止状态；条件、观察、自然表情和未知位置不猜测",
        );
      for (let O of to(
        x,
        R,
        A,
        P,
        A.changeAt !== "none" ? (D ?? "") : "",
        u,
        h,
        t,
        s,
      ))
        T(
          "source-phase",
          `${O.actor}在本段 end 已执行“${O.predicate}”，但该明确头部动作属于本批后续原文阶段`,
          "保留原文明确回头或转头的发生位置；当前源舞台动作尚未授权该角色回头时，不以自然反应提前执行。普通注视、微笑及省略头部状态不猜测",
        );
      for (let O of no(
        x,
        R,
        A,
        P,
        A.changeAt !== "none" ? (D ?? "") : "",
        u,
        h,
        t,
        s,
      ))
        T(
          "source-phase",
          `${O}在本段 end 已攥紧拳头，但该明确握拳动作属于本批后续原文阶段`,
          "本段只完成当前原文事件，握拳前保持此前手部状态；到对应动作编号再握拳。不要提前改写上一镜 end 或本镜 start，也不要删改对白、动作编号或发生顺序",
        );
      for (let O of ro(
        x,
        R,
        A,
        P,
        A.changeAt !== "none" ? (D ?? "") : "",
        u,
        h,
        t,
        s,
        r,
        B,
      ))
        T(
          "source-phase",
          `${O.actor}在本段 end 已执行“${O.predicate}${O.target}”，但该明确开启动作属于本批后续原文阶段`,
          "把明确施动者完成的开门、开窗或开启已命名物件保留到对应原文编号阶段；本段仅执行当前源动作，静态已开放状态不等于本段再次执行，不得把后续动作移入当前结束快照",
        );
      if (!(W.test(V(v)) && !F)) {
        let O = Ot(De, He).filter(
            (L) =>
              !(
                ss(L, o) &&
                F &&
                L.toProp &&
                _(F).startsWith(L.toProp.value + "（") &&
                /(?:掏(?:出)?|拿出自己的|拿起自己的)(?:一部|自己的)?手机(?!支架)/.test(
                  _(F),
                )
              ),
          ),
          ue = pt(v, s, r, B);
        if (A.changeAt !== "none") {
          if (t.requireState && F) {
            for (let z of Hi(F, De, s, t.characterRelations))
              T(
                "action-state",
                `${z}起身前已明确站立，本段不能以站到站冒充原文起身`,
                "回看本批最初摆位与已确认前态，未知姿态不要默认站立；原文起身前应有其支持的低位前提。不能仅把本段 start 改成坐来遮掩前镜站姿，也不能添加原文没有的先坐下动作；按原文修正同批起止状态",
              );
            if (!Hr)
              for (let z of qi(F, A.start, De, s, r, B))
                T(
                  "action-state",
                  `${z}放回前已明确位于同一容器内，本段不能以原位到原位冒充放回`,
                  "当前实际保留的 action 未通过同物同盒可见取放验证；请用同一角色从唯一容器拿起同一道具，再放回同一容器的简单表述，不附加人物迁移或后续合盖。承接真实动前状态，不把步骤只写在 visual；未知位置或多容器不猜测，不据过滤后的动作声称原始模型没写取物",
                );
            let ee =
              v.includes("先从") &&
              v.includes("随后把") &&
              D &&
              F === D
                ? Qn(D, A, s, r, H)
                : void 0;
            ee &&
              v === ee.action &&
              !Xn(
                x,
                R,
                A,
                ee,
                t,
                s,
                r,
                h
                  .slice(
                    (t.previous ?? []).flatMap((z) => z.timeline ?? []).length,
                  )
                  .map((z) => ({ ...z.shot, timeline: [z.segment] })),
                !i.some(
                  (z) =>
                    z.shotIndex < I ||
                    (z.shotIndex === I && z.segmentIndex < k),
                ),
              ) &&
              T(
                "action-state",
                "当前规范化取放微过程未承接实际同场景已确认的同物同容器开放状态",
                "按实际已验证前镜重新确认容器内物品和开盒来源；未知、关闭、他人持物、未验证候选或 NONE 自写状态不能作为取放许可",
              );
            let ye = jt(F, G + F, s, r),
              Ce = D && F === D ? jt(D, D + A.start + A.end, s, r) : void 0,
              we = h
                .slice(
                  (t.previous ?? []).flatMap((z) => z.timeline ?? []).length,
                )
                .map((z) => ({ ...z.shot, timeline: [z.segment] }));
            (Ce &&
              v === fs(Ce) &&
              !ps(x, R, A, Ce, t, s, r, we) &&
              !Ji(
                x,
                R,
                A,
                Ce,
                t,
                s,
                r,
                we,
                !i.some(
                  (z) =>
                    z.shotIndex < I ||
                    (z.shotIndex === I && z.segmentIndex < k),
                ),
              ) &&
              T(
                "action-state",
                "当前规范化开门微过程未承接实际同世界同场景已确认站姿与全开门",
                "实际发布前重新检查完整已接受前史；未知、关闭、半开、低位或门外状态不能由当前 start、动作形容词或未验证候选前段自证许可",
              ),
              Re &&
                De.doors.get("local") !== "full" &&
                T(
                  "action-state",
                  "当前微过程以全开门开始，但真实已确认门前态不是全开",
                  "当前 action 的全开形容词不能自证初态；承接已确认的关闭或半开状态，真正未知也不能由动作自行补成全开",
                ),
              de?.approach &&
                (H?.postures.get(de.actor) !== "站" ||
                  H?.doors.get("local") !== "full" ||
                  !U ||
                  ne(U.shot) !== ne(x) ||
                  [...(H?.regions.values() ?? [])].some(
                    (z) => z.actor === de.actor && z.side === "外",
                  )) &&
                T(
                  "action-state",
                  `${de.actor}走向当前门的准备未承接真实同场景已确认站立与全开门，或存在明确门外/离场事实`,
                  "先承接已接受的同世界同场景站姿；当前 start、raw 走位或全开形容词不能自证未知前态。只许可该人物走向当前唯一同门，不跨门、不去别的房间、不移动其他人物或改变交接关系",
                ),
              ye &&
                De.doors.get("local") === "full" &&
                !Re &&
                T(
                  "action-state",
                  ms(ye),
                  "承接已确认的全开状态，不抹去前镜事实或把 start 偷改成关闭；当前单一原文开门宏动作内如需可见准备，实际 action 用同一人物将唯一同门带拢至半开，再拉开或推开同门，并结束于全开。只许可当前阶段这两步，不迁移其它物件、不提前后续门事件，也不把过程只写在 visual",
                ));
          }
          (p.push(...pt(v, s, r, new Set([...B, ...c]))),
            F && p.push(...pt(F, s, r, new Set([...B, ...c]))));
          let L = F ? Gi(F, s, r, B, x.sceneName) : void 0;
          if (L && F)
            for (let [ee, ye] of ir(F, s, t.characterRelations))
              L.postures.set(ee, ye);
          if (
            (L?.doors.get("local") === "closed" &&
              Hn(A.end, r, s) &&
              T(
                "action-state",
                "原文当前动作已使唯一同门关闭，本段 end 却明确仍打开",
                "完成原文已要求的关门结果，不臆造关门人；未说明开度的打开也明确不是关闭，真正未知结束状态保持未知",
              ),
            L)
          )
            for (let ee of Ot(L, He))
              T(
                "action-state",
                `原文当前动作已使${ee.label}达到“${ee.before}”，本段 end 却为“${ee.after}”`,
                "结束快照必须符合本段已执行的明确拿取、交接、放置、起坐或进出结果；原文编号证明动作来源与顺序，不能授权相反的结束事实；未知结果保持未知，不猜测或后台改写",
              );
          if (D && L)
            for (let ee of Xi(A.end, L, D, s, x.sceneName ?? ""))
              T(
                "action-state",
                `原文当前动作已完成${ee}，本段 end 却明确仍未完成该进出结果`,
                "start 或 end 阶段必须实际完成本次原文动作，结束快照只写该阶段完成后的真实结果；未坐下与未入屋不同，下一 none 段不能继续漏掉已要求完成的宏动作",
              );
          if (F && t.requireState)
            for (let ee of so(F, A.end, s, r, B))
              T(
                "action-state",
                `原文当前动作已要求完成${ee}的开启结果，本段 end 却明确仍关闭或未打开`,
                "本段 start 或 end 阶段必须实际完成当前源开启动作；门只拉开一条缝仍是已打开，手握门把且门关闭不是完成。当前源组已明确随后关闭时保留完整顺序，未知结束状态不猜测，none 续片不能替代执行",
              );
        }
        if (
          (A.changeAt === "none" &&
            t.requireState &&
            yn(A.start) !== yn(A.end) &&
            (Zn(v) || N?.motion) &&
            !(C && !C.atCueBoundary) &&
            !(ys.test(v + (N?.action ?? "")) && !C) &&
            T(
              "state-change",
              "本段快照不同且含明确当前动作，却标为无变化 none",
              "按原文当前发生的塞入、进屋、离开、开关门等动作填写实际 start 或 end；未来末句触发动作保持尚未执行状态，不能以 none 漏演",
            ),
          t.requireState &&
            !D &&
            A.changeAt !== "none" &&
            N &&
            !N.motion &&
            (ue.length || O.length) &&
            T(
              "source-evidence",
              "静态开场舞台快照不能授权当前新增的实际变化",
              "使用当前批次支持该动作的完整原文舞台证据，不能从 fullScriptContext 偷用未来递物或起身动作",
            ),
          !D && A.changeAt !== "none" && (O.length || ue.length || N?.motion))
        ) {
          let L = C ?? uo(R, A, t);
          L &&
            (A.changeAt !== L.phase || !L.atCueBoundary) &&
            T(
              "source-phase",
              `原文动作相对于对白应在${L.phase === "start" ? "开头" : "结尾"}完成，本段阶段或长对白片段位置不符`,
              L.phase === "start"
                ? "先动作再讲话必须在该条原对白的首段完成一次，changeAt 写 start，后续段保持完成状态且不重放"
                : "讲完最后一句再动作必须在该条原对白的最后片段完成一次，changeAt 写 end，前面片段保持开始状态；必要时拆出触发句短段",
            );
        }
        let j = D && F === D ? sr(x, R, A, D, s, r, t) : void 0;
        for (let L of O)
          (A.changeAt === "none" ||
            (D
              ? !(
                  j &&
                  v === _(j.action) &&
                  L.prop === j.prop &&
                  L.fromProp?.kind === "holder" &&
                  L.fromProp.value === j.giver &&
                  L.toProp?.kind === "holder" &&
                  L.toProp.value === j.actor
                ) && !Ss(D, L, s, r, B, x.sceneName, t.characterRelations)
              : !Kn(Be, L, s, x.sceneName))) &&
            T(
              "state-change",
              `${L.label}从“${L.before}”变为“${L.after}”，本段${A.changeAt === "none" ? "却标为无变化" : "没有对应的明确动作"}`,
              "依据当前段实际动作填写起止状态和 changeAt；变化尚未发生时保持开始状态，不提前采用后续结尾",
            );
        let pe = oe(V(Be), s, r, B, x.sceneName);
        De.doors.get("local") === "closed" &&
          Hn(A.end, r, s) &&
          !(
            A.changeAt !== "none" &&
            F &&
            We(F, s, r, B, x.sceneName).affectedDoors.has("local") &&
            We(F, s, r, B, x.sceneName).facts.doors.get("local") !== "closed"
          ) &&
          T(
            "state-change",
            "已确认关闭的同门在当前 end 被写成打开，本段没有对应开门许可",
            "保留已确认关闭状态或在当前原文开门阶段实际执行；none 保留的未来动作不执行，打开只证明非关闭而不猜全开程度",
          );
        for (let L of Ot($e, pe))
          Ot(He, pe).find(
            (ye) => ye.label === L.label && ye.after === L.after,
          ) &&
            !Kn(Be, L, s, x.sceneName) &&
            T(
              "action-state",
              `${L.label}在当前动作中为“${L.after}”，与开始及结束状态均矛盾`,
              "按当前段实际动作修正状态，不能引用后文动作作为当前已成立的事实",
            );
      }
      (S.set(
        je,
        A.changeAt === "none"
          ? ke(De, He, B)
          : hs(De, He, F || void 0, s, r, B, !0, x.sceneName),
      ),
        $.after(S.get(je)),
        y.set(je, { shot: x, segment: R, state: A }),
        ht(A) && E.set(ne(x), { shot: x, segment: R, state: A }),
        g.push(R),
        h.push({ shot: x, segment: R }));
    }
  for (let I of d.values())
    if (!p.some((x) => Qi(I, x))) {
      let x = Math.max(0, e.length - 1),
        k = Math.max(0, (e[x]?.timeline?.length ?? 1) - 1);
      i.push({
        code: "source-action",
        shotIndex: x,
        segmentIndex: k,
        issue: `原文明确舞台动作“${I.label}”没有在本批分镜的实际变化阶段执行`,
        suggestion:
          "保留原文动作及发生顺序，在对应 start 或 end 阶段至少执行一次；none 段不能用保留的未来或已完成动作冒充当前执行；只修正当前批次，不能删改对白",
      });
    }
  return i;
}
function fr(e) {
  if (e === void 0) return;
  if (!Array.isArray(e) || e.length > 100)
    throw new Error(
      "人物造型绑定格式不正确",
    );
  let t = new Set();
  return e.map((n) => {
    if (
      !n ||
      typeof n != "object" ||
      typeof n.character != "string" ||
      !n.character.trim() ||
      n.character.length > 80 ||
      typeof n.assetName != "string" ||
      !n.assetName.trim() ||
      n.assetName.length > 80 ||
      t.has(n.character.trim())
    )
      throw new Error(
        "人物造型绑定重复或缺少名称",
      );
    return (
      t.add(n.character.trim()),
      { character: n.character.trim(), assetName: n.assetName.trim() }
    );
  });
}
var Q = (e) => e.trim().replace(/^@/, "");
var ie = (e) => e.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
var me = (e) => e.replace(/“[^”]*”|「[^」]*」|『[^』]*』|"(?:[^"\\]|\\.)*"/g, "");
var Ns = (e) =>
    [
      ...(e.timeline ?? []).flatMap((t) => [
        t.action,
        t.continuityState?.start ?? "",
        t.continuityState?.end ?? "",
      ]),
      e.structuredPrompt?.sceneState ?? "",
    ].map(me).join(`
`);
var Jt = /(厨房|餐厅|客厅|卧室|书房|楼道|走廊|电梯|浴室|卫生间|阳台|楼梯间)/u;
function mr(e) {
  let t = e.timeline ?? [],
    n = e.structuredPrompt;
  if (
    !n ||
    n.characters.length !== 1 ||
    n.scenes.length !== 2 ||
    t.some((y) => y.dialogue?.trim())
  )
    return null;
  let s = t.filter(
    (y) =>
      y.continuityState?.changeAt === "start" ||
      y.continuityState?.changeAt === "end",
  );
  if (s.length !== 1) return null;
  let r = s[0],
    i = r.continuityState,
    o = Q(n.characters[0]),
    a = r.verifiedSourceAction?.trim();
  if (
    !a ||
    !i.evidence?.trim() ||
    !a.startsWith(o) ||
    !a.includes(i.evidence.trim()) ||
    !/(跟随|跟拍|移动镜头)/u.test(r.camera) ||
    /(固定|切镜|反打|切换)/u.test(r.camera) ||
    /(想起|想象|回忆|如果|假如|梦见)/u.test(me(a))
  )
    return null;
  let c = Q(e.sceneName),
    d = c.match(Jt)?.[0] ?? c;
  if (
    !n.scenes.map(Q).includes(c) ||
    !me(a).includes(d) ||
    !/(上楼|下楼|走进|走入|走到|进入|穿过|经过|进屋|出门)/u.test(me(a))
  )
    return null;
  let l = new RegExp(
      `^@?${ie(o)}\\s*(?:已经|正在|仍|已|正)?(?:站|坐|蹲|停留|待)?在\\s*([^，。；;\\n]+)`,
      "u",
    ),
    u = new RegExp(
      `^@?${ie(o)}\\s*(?:已经|已)(?:走进|走入|进入|到达|走到)\\s*([^，。；;\\n]+)`,
      "u",
    ),
    f = me(i.end.trim());
  if (
    /(?:又|再|重新|随后|接着|但)[^，。；;\\n]{0,5}(?:返回|离开|走出|退出|回到)/u.test(
      f,
    )
  )
    return null;
  let m = i.start.trim().match(l)?.[1],
    p = f.match(l)?.[1] ?? f.match(u)?.[1];
  if (!m || !p || !p.includes(d) || m.includes(d)) return null;
  let g = m.match(Jt)?.[0],
    h = n.scenes
      .map(Q)
      .find((y) => y !== c && (m.includes(y) || !!(g && y.includes(g))));
  return !h ||
    t.some(
      (y) =>
        y !== r &&
        (y.continuityState?.changeAt !== "none" ||
          !y.actionContinuation ||
          y.verifiedSourceAction !== a),
    )
    ? null
    : { actor: o, origin: h, destination: c, startRoom: g, room: d };
}
function go(e, t = {}) {
  let n = [],
    s = e.structuredPrompt;
  if (!s) return n;
  let r = new Set((t.knownScenes ?? [e.sceneName, ...s.scenes]).map(Q)),
    i = [
      ...new Set(
        (e.timeline ?? []).flatMap((S) => {
          let E = S.continuityState?.domain?.split(/[|｜]/)[0].trim();
          return E && r.has(Q(E)) ? [Q(E)] : [];
        }),
      ),
    ];
  i.length > 1
    ? n.push({
        code: "multiple-scene-domains",
        severity: "error",
        kind: "scenes",
        names: i,
        evidence: i.join(" → "),
        message: `本镜时间轴跨越${i.join("、")}，请按实际场景拆镜，不能把多个地点合并为同一拍摄现场`,
      })
    : i.length === 1 &&
      (Q(e.sceneName) !== i[0] ||
        s.scenes.length !== 1 ||
        Q(s.scenes[0]) !== i[0]) &&
      n.push({
        code: "scene-domain-conflict",
        severity: "error",
        kind: "scenes",
        names: i,
        evidence: i[0],
        message: `场景名单“${s.scenes.join("、")}”及镜头场景“${e.sceneName}”与时间轴明确地点“${i[0]}”不一致，请核对原文后统一`,
      });
  let o = Ns(e),
    a = o
      .split(/[。；;\n]/u)
      .map((S) => S.trim())
      .filter(
        (S) =>
          S &&
          !/(?:回忆|想起|想象|照片|如果|假如|没有|并非|不再|尚未|未曾)/u.test(
            S,
          ),
      );
  if (
    !a.some((S) =>
      /(?:将|把)[^。；\n]{0,20}(?:蒸熟|煮熟|烤熟|炸熟|炒熟)|(?:正在|开始)(?:蒸|煮|烤|炸|炒)/u.test(
        S,
      ),
    )
  )
    for (let S of t.propAssets ?? []) {
      if (!s.props.some((k) => Q(k) === Q(S.name)) || !S.description) continue;
      let E = S.description
        .split(/[，。；;\n]/u)
        .filter((k) => !/(?:不是|并非|不要|未|不画|没有)/u.test(k))
        .join("；");
      if (
        !/(?:熟[^；]{0,6}(?:鱼|蟹|虾|食)|(?:鱼|蟹|虾)[^；]{0,5}熟|清蒸|红烧|油炸|烤熟|煮熟|蒸熟)/u.test(
          E,
        )
      )
        continue;
      let w = Q(S.name).split(/[-—·（(]/u)[0];
      if (!w) continue;
      let b = ie(w);
      if (
        a.some((k) =>
          new RegExp(
            `(?:熟|清蒸|红烧)${b}|${b}(?:已|已经)(?:蒸|煮|烤)熟`,
            "u",
          ).test(k),
        )
      )
        continue;
      let I = new RegExp(
          `(?:活体|活)${b}|${b}[-—\xB7（(]活体|${b}(?!缸)[^，。；\\n]{0,15}(?:游动|爬动)|(?:水箱|鱼缸)(?:里|中|里的|中的)[^，。；\\n]{0,8}${b}`,
          "u",
        ),
        x = a.find((k) => I.test(k));
      x &&
        n.push({
          code: "prop-stage-conflict",
          severity: "error",
          kind: "props",
          names: [S.name],
          evidence: x,
          message: `道具${S.name}的参考资料是熟食，但当前画面为“${x}”；请按原文选择活体阶段素材，并同步核对本镜名单，不能同时上传后续熟食图`,
        });
    }
  let d = [...new Set((t.knownCharacters ?? []).map(Q).filter(Boolean))].sort(
      (S, E) => E.length - S.length,
    ),
    l = d.length
      ? new RegExp(
          `^@?(${d.map(ie).join("|")})\\s*[（(]([^\\n]*)[）)]\\s*$`,
          "u",
        )
      : null,
    u = new Set();
  for (let S of e.timeline ?? [])
    if (!(!l || S.actionContinuation || !S.verifiedSourceAction?.trim()))
      for (let E of S.verifiedSourceAction.split(`
`)) {
        let w = me(E.trim()).match(l);
        if (!w) continue;
        let [, b, $] = w;
        s.characters.some((I) => Q(I) === b) ||
          u.has(b) ||
          /电话(?:另一端|另一头|那头|里|中)|画外音|旁白|只闻其声|不出镜|未出镜|照片|相片|画像|回忆中|想象中/u.test(
            $,
          ) ||
          (/站在|坐在|蹲在|走[向到出进]|拿[起出着]|递[给到]|捞|扶[着起]|推门|进[屋门]|拉[着住起]|掏出|拎[着起]|攥着/u.test(
            $,
          ) &&
            (u.add(b),
            n.push({
              code: "visible-actor-omitted",
              severity: "error",
              kind: "characters",
              names: [b],
              evidence: E.trim(),
              message: `${b}在本镜原文动作“${E.trim()}”中执行画面动作，却未列入出镜名单；请按本镜实际拍摄内容核对并关联角色，不得只保留声线或删除原动作`,
            })));
      }
  let f = (e.timeline ?? []).flatMap((S) => [
    S.continuityState?.start ?? "",
    S.continuityState?.end ?? "",
  ]);
  for (let S of e.timeline ?? []) {
    let E = S.continuityState,
      w = S.verifiedSourceAction;
    if (
      !E ||
      !w ||
      E.changeAt === "none" ||
      !E.evidence ||
      !w.includes(E.evidence)
    )
      continue;
    let b = me(w),
      $ = me(E.end);
    for (let I of r) {
      let x = I.match(Jt)?.[0] ?? I;
      new RegExp(
        `(?:走进|走入|走到|进入|回到|摆进|放进)[^，。；]{0,5}${ie(x)}`,
        "u",
      ).test(b) &&
        /(?:尚未|还未|仍未|未曾)(?:进入|进屋|进门|到达|完成)/u.test($) &&
        !$.includes(x) &&
        n.push({
          code: "source-destination-unreached",
          severity: "error",
          kind: "scenes",
          names: [I],
          evidence: E.end,
          message: `原文单次动作已包含到达${I}后的步骤，但完成状态仍为“${E.end}”；必须完整拍完本节点的全部动作，不能只执行前半句或用原文编号掩盖漏演`,
        });
    }
  }
  for (let S of r) {
    if (Q(e.sceneName) === S || s.scenes.some(($) => Q($) === S)) continue;
    let E = d.map(ie).join("|");
    if (!E) continue;
    let w = new RegExp(
        `^@?(?:${E})\\s*(?:已经|正在|仍|已|正)?(?:站|坐|蹲|停留|待)?在\\s*${ie(S)}`,
        "u",
      ),
      b = f
        .flatMap(($) => me($).split(/[。；;，,\n]/u))
        .map(($) => $.trim())
        .find(
          ($) =>
            w.test($) &&
            !/(?:照片|相片|回忆|想起|想象|如果|假如|可能|将会|未|不|没有|电话(?:另|那)|画外)/u.test(
              $,
            ),
        );
    if (b) {
      let $ = /^(?:门口|门边|门后|入口)/u.test(
        b.slice(b.indexOf(S) + S.length),
      );
      n.push({
        code: "scene-position-conflict",
        severity: $ ? "review" : "error",
        kind: "scenes",
        names: [S],
        evidence: b,
        message: $
          ? `本镜场景“${e.sceneName}”与位置“${b}”涉及相邻门口；需核对是否能连续拍摄出入过程`
          : `本镜场景“${e.sceneName}”与人物明确位置“${b}”冲突；请结合原文核对起止位置与出入过程，需要跨地点时拆分，不可只改 domain 或省略尚未完成的移动`,
      });
    }
  }
  let m = Jt,
    p = Q(e.sceneName).match(m)?.[0];
  if (p && d.length) {
    let S = new RegExp(
      `^@?(?:${d.map(ie).join("|")})\\s*(?:已经|正在|仍|已|正)?(?:站|坐|蹲|停留|待)?在\\s*([^，。；;\\n]{1,24})`,
      "u",
    );
    for (let E of f
      .flatMap((w) => me(w).split(/[。；;，,\n]/u))
      .map((w) => w.trim())) {
      let w = E.match(S)?.[1];
      if (!w) continue;
      let b = w.match(m)?.[0];
      if (
        !b ||
        b === p ||
        /(?:照片|相片|回忆|想起|想象|如果|假如|可能|将会|未|不|没有|电话(?:另|那)|画外)/u.test(
          E,
        ) ||
        n.some((I) => I.code === "scene-position-conflict" && I.evidence === E)
      )
        continue;
      let $ = /(?:门口|门边|门后|入口)/u.test(w);
      n.push({
        code: "scene-position-conflict",
        severity: $ ? "review" : "error",
        kind: "scenes",
        names: [b],
        evidence: E,
        message: $
          ? `本镜场景“${e.sceneName}”与位置“${E}”涉及相邻门口；需核对镜头是否可连续看到出入过程，不能仅凭门口名称自动判定跨场景`
          : `本镜场景“${e.sceneName}”与人物明确位置“${E}”属于不同空间；按原文将尚未完成的移动与其他房间的表演拆开，不得把起点直接改成终点`,
      });
    }
  }
  let g = [...new Set((t.knownProps ?? []).map(Q).filter(Boolean))].sort(
      (S, E) => E.length - S.length,
    ),
    h = f
      .flatMap((S) => me(S).split(/[。；;，,\n]/u))
      .map((S) => S.trim())
      .filter(
        (S) =>
          !/(?:照片|相片|画像|回忆|想起|想象|如果|假如|可能|将会|将要|准备|打算|未|不|没有|并非|电话(?:另|那)|画外|藏在|衣服内|口袋内|怀里)/u.test(
            S,
          ),
      );
  for (let S of g) {
    if (
      s.props.some(
        (k) =>
          Q(k) === S ||
          new RegExp(`^${ie(S)}[-—\xB7（(]`, "u").test(Q(k)),
      )
    )
      continue;
    let E = `@?${ie(S)}(?:子)?`,
      w =
        "(?:(?:这|那|一|两|几|个|只|块|件|袋|把|条|张|副|套|串|黑色|白色|红色|蓝色|绿色|黄色|透明|破旧|崭新|已拆开|拆开|未拆开|打开|封好|的)\\s*){0,8}",
      b =
        "(?:(?!(?:[^、和与及]{0,12})(?:看|说|想|望|放|走|指|在|拿|拎|握|抱|捧|递))[^，。；;\\n、和与及]{1,12}[、和与及]\\s*)*",
      $ = new RegExp(
        `(?:拿着|拎着|提着|抱着|捧着|握着|攥着|手持|手中(?:仍|还)?(?:拿|提|握|拎)?着?|手里(?:仍|还)?(?:拿|提|握|拎)?着?)\\s*${b}${w}${E}(?=[\\s，。；;、和与及]|$)`,
        "u",
      ),
      I = new RegExp(
        `${E}\\s*(?:仍|已|还|也)?(?:在|放在|摆在|落在)(?:[^，。；\\n]{0,12}(?:手中|手里|桌上|柜上|地上|桌面|柜面))`,
        "u",
      ),
      x = h.find((k) => {
        let R = g
          .filter((P) => P.length > S.length && P.includes(S))
          .reduce((P, T) => P.replaceAll(T, "□"), k);
        return $.test(R) || I.test(R);
      });
    x &&
      n.push({
        code: "visible-prop-omitted",
        severity: "error",
        kind: "props",
        names: [S],
        evidence: x,
        message: `${S}在本镜起止状态“${x}”中明确可见，却未列入道具名单；请结合原文一并校准名单和状态，不能只删参考图而保留错误持物关系`,
      });
  }
  for (let S of d) {
    if (u.has(S) || s.characters.some((I) => Q(I) === S)) continue;
    let E = `@?${ie(S)}`,
      w = "(?:仍|正|已经|已|还|一直)?\\s*",
      b = new RegExp(
        `(?:^${E}\\s*${w}(?:站在|坐在|蹲在|拉着|牵着|扶着|抱着|握着|搂着)|被\\s*${E}\\s*${w}(?:拉着|牵着|扶着|抱着|握着|搂着))`,
        "u",
      ),
      $ = f
        .flatMap((I) => me(I).split(/[。；;，,\n]/u))
        .map((I) => I.trim())
        .find(
          (I) =>
            b.test(I) &&
            !/(?:照片|相片|画像|回忆|想起|梦见|想象|如果|假如|可能|将会|将要|准备|打算|未|不|没有|并非|电话(?:另|那)|画外)/u.test(
              I,
            ),
        );
    $ &&
      (u.add(S),
      n.push({
        code: "visible-actor-omitted",
        severity: "error",
        kind: "characters",
        names: [S],
        evidence: $,
        message: `${S}在本镜起止状态“${$}”中实际在场或发生身体接触，却未列入出镜名单；请核对原文并关联角色，不能把静默者或牵手的另一方删掉`,
      }));
  }
  for (let S of s.characters) {
    let E = Q(S);
    if (!E) continue;
    let w = `@?${ie(E)}\\s*(?:[（(]\\s*)?(?:在\\s*)?`,
      b = new RegExp(
        `${w}(?:电话(?:另一端|另一头|那头)|(?:另一处|别处|其他地方|另一个地点)[^，。；\\n]{0,10}(?:回复|回|发送|发|接听)(?:语音|电话)|画外音|旁白|仅(?:有)?声音|只闻其声|未出镜|不出镜)`,
        "u",
      ),
      $ = o.match(b)?.[0],
      I = new RegExp(
        `(?:镜头|画面)(?:切到|切向|转向|对准|呈现|出现)[^，。；\\n]{0,12}@?${ie(E)}|@?${ie(E)}\\s*(?:已经|正在|仍|已|正)?(?:出现在画面|走入镜头|进入画面|入镜|出镜)|(?:画面中|镜头中)[^，。；\\n]{0,12}@?${ie(E)}`,
        "u",
      ).test(o.replace(b, " ")),
      x = new RegExp(
        `@?${ie(E)}\\s*(?:已经|正在|仍|已|正)?(?:站|坐|蹲|靠|走|躺)(?:在|到|于|向)`,
        "u",
      ).test(o);
    $ &&
      !I &&
      !x &&
      n.push({
        code: "offscreen-in-visual-cast",
        severity: "error",
        kind: "characters",
        names: [E],
        evidence: $,
        message: `${E}被明确写为电话或画外人物，却进入本镜出镜名单；请核对真实画面，画外对白保留原说话人和声线，不因此增加现场演员`,
      });
  }
  if (t.sourceShots?.length) {
    let S = t.sourceShots.map(Ns).join(`
`);
    for (let E of ["characters", "props"]) {
      let w = s[E].map(Q).filter((b) => b && !o.includes(b) && S.includes(b));
      w.length &&
        n.push({
          code: "outside-fragment-only",
          severity: "review",
          kind: E,
          names: w,
          evidence: w.join("、"),
          message: `${w.join("、")}只在原大段其他时间段找到画面描述，本镜没有局部出镜证据；请按当前时间轴与原文重新确认名单，勿直接沿用整段素材并集`,
        });
    }
  }
  let y = mr(e);
  if (y)
    for (let S of n) {
      let E = [y.origin, y.destination, y.startRoom, y.room];
      [
        "scene-domain-conflict",
        "multiple-scene-domains",
        "scene-position-conflict",
      ].includes(S.code) &&
        S.names.every((w) => E.includes(w)) &&
        (S.code !== "scene-position-conflict" ||
          S.evidence.replace(/^@/, "").startsWith(y.actor)) &&
        ((S.severity = "review"),
        (S.message = `原文单次移动从${y.origin}连续到${y.destination}，已保留路线参考和跟随镜头；需检查实际画面移动是否完整，不能把起点改成终点或重复动作`));
    }
  for (let S of n) {
    if (S.code !== "scene-position-conflict" || S.severity !== "error")
      continue;
    let E = d.find(($) => S.evidence.replace(/^@/, "").startsWith($));
    if (!E) continue;
    let w = S.names[0].match(Jt)?.[0] ?? S.names[0];
    (e.timeline ?? []).some(($) => {
      let I = $.continuityState,
        x = $.verifiedSourceAction;
      return !x ||
        !I ||
        !I.evidence ||
        !x.startsWith(E) ||
        !x.includes(I.evidence) ||
        !me(I.start).includes(S.evidence)
        ? !1
        : new RegExp(
            `${ie(w)}[^，。；]{0,8}探出(?:头|身)`,
            "u",
          ).test(me(x)) &&
            new RegExp(
              `^@?${ie(E)}[^，。；]{0,8}${ie(w)}[^，。；]{0,8}探出(?:头|身)`,
              "u",
            ).test(me(I.end));
    }) &&
      ((S.severity = "review"),
      (S.message = `${E}按原文从${w}探头，机位留在${e.sceneName}；需检查参考空间的相邻门口和实际遮挡，不可把探头改成整个人已走入拍摄房间`));
  }
  return n;
}
var xe =
  "画面全程无字幕、无文字叠加、无水印、无 logo、无额外文字标识；无背景音乐、无 BGM、无配乐，只保留纯画面、剧情人声与环境/动作音效。";
function Wt(e) {
  let t = e.trim();
  return t ? (t.startsWith("@") ? t : `@${t}`) : "";
}
function pr(e) {
  return e.map(Wt).filter(Boolean).join("，") || "未指定";
}
function Kt(e, t) {
  if (t === pn || gn(e.prompt)) return Vn(e);
  if (t === mn || _e(e.prompt)) return Qr(e);
  if (t === Je || e.prompt?.startsWith(Ye)) return es(e, xe);
  let n = e.structuredPrompt;
  if (!n) return e.prompt ?? "";
  let s = e.timeline?.[0]?.continuityState,
    r = e.timeline?.at(-1)?.continuityState,
    i = [
      "【出镜角色-物品-场景】",
      `人物：${pr(n.characters)}`,
      `场景：${pr(n.scenes.length ? n.scenes : e.sceneName ? [e.sceneName] : [])}`,
      `物品：${pr(n.props)}`,
    ];
  if (
    (n.voiceBindings.length &&
      i.push(
        `角色-声线绑定：${n.voiceBindings.map((o) => `${Wt(o.character)}→${o.voice}`).join("；")}`,
      ),
    n.characterLooks?.length &&
      i.push(
        `人物造型：${n.characterLooks.map((o) => `${Wt(o.character)}使用${Wt(o.assetName)}参考图`).join("；")}。同一人物不重复出镜。`,
      ),
    s
      ? i.push(
          "",
          "【素材与场景状态】",
          `叙事时空：${s.domain}。起始状态：${s.start}`,
        )
      : n.sceneState &&
        i.push(
          "",
          "【素材与场景状态】",
          n.sceneState,
        ),
    e.timeline?.length)
  ) {
    i.push("", "【镜头】");
    for (let o of e.timeline) {
      let a = o.startSeconds.toFixed(1).replace(/\.0$/, ""),
        c = o.endSeconds.toFixed(1).replace(/\.0$/, "");
      if (
        (i.push(
          `[${a}–${c}秒]，${o.shotSize}，${o.camera}：${o.action}`,
        ),
        o.continuityState)
      ) {
        let d = o.continuityState;
        (i.push(
          `本段起始状态：${d.start}；本段结束状态：${d.end}。`,
        ),
          d.changeAt !== "none" &&
            o.verifiedSourceAction?.trim() &&
            i.push(
              `本段原文动作：${o.verifiedSourceAction} 与本段动作描述为同一事件，以原文动作及顺序为准，按上述阶段执行一次，不重复表演。`,
            ),
          i.push(
            d.changeAt === "none"
              ? "本段不发生状态变化，保持起始状态的位置、姿态和持物关系；动作描述中的后续变化尚未到执行阶段，已完成的变化也不重复执行。"
              : o.dialogue?.trim()
                ? d.changeAt === "start"
                  ? "上述动作按原有顺序在本段开头完成一次，再说本段台词，随后保持结束状态。"
                  : "先完整说完本段台词，再按动作描述的原有顺序完成动作，于本段末尾达到结束状态；不得在台词结束前提前执行。"
                : "从本段起始状态出发，按动作描述的原有顺序连续展开，到本段结束时达到结束状态；不跳过过程，不重复已完成动作。",
          ));
      }
      (o.actionContinuation &&
        i.push(
          o.continuityState?.changeAt === "none"
            ? "承接前段同一句台词与既有状态；不提前执行待后段触发的动作，不重新执行已完成动作。"
            : o.continuityState?.changeAt === "end"
              ? o.dialogue?.trim()
                ? "接续前段讲话，完整说完本段末片台词后，再执行上述尚未执行的动作一次；已完成动作不重演。"
                : "承接前段既有状态，连续展开本段无对白动作过程，仅执行尚未完成的动作，不重演已完成动作。"
              : "承接前段已开始的同一动作与讲话，仅继续本段，不重新执行已完成动作。",
        ),
        o.dialogue?.trim() &&
          i.push(
            `【${o.speaker ? Wt(o.speaker) : ""}台词】：“${o.dialogue}”`,
          ));
    }
  }
  return (
    n.performance && i.push("", "【表演】", n.performance),
    r
      ? i.push(
          "",
          "【关键锁定】",
          `尾帧状态：${r.end}`,
        )
      : n.continuity &&
        i.push("", "【关键锁定】", n.continuity),
    n.visualStyle &&
      i.push("", "【视觉风格】", n.visualStyle),
    i.push(
      "",
      "全局执行规则：",
      n.globalRules || xe,
    ),
    i
      .join(
        `
`,
      )
      .trim()
  );
}
function ct(e) {
  let t = e.indexOf("{"),
    n = -1,
    s = 0,
    r = !1,
    i = !1;
  for (let d = t; d >= 0 && d < e.length; d++) {
    let l = e[d];
    if (r) i ? (i = !1) : l === "\\" ? (i = !0) : l === '"' && (r = !1);
    else if (l === '"') r = !0;
    else if (l === "{") s++;
    else if (l === "}" && --s === 0) {
      n = d;
      break;
    }
  }
  let o = t >= 0 ? e.slice(t, n > t ? n + 1 : e.length) : "",
    a = (d, l, u) => {
      let f = l === null ? null : Math.max(0, Math.min(o.length, l)),
        m = f === null ? "" : o.slice(0, f),
        p = m.split(`
`).length,
        g =
          f === null
            ? 0
            : f -
              m.lastIndexOf(`
`),
        h =
          f === null
            ? "解析器未提供可核实的错误位置"
            : `位置 ${f}（结构体内从 0 计，UTF-16），第 ${p} 行第 ${g} 列`;
      return Object.assign(new Error(d), {
        code: "INVALID_MODEL_JSON",
        correctionHint: `JSON 结构诊断：${h}；${u}。重新生成完整 JSON，保留全部原文动作与对白，不在本地补标点或删除坏行。`,
      });
    };
  if (t < 0 || n <= t)
    throw a(
      "模型没有返回可读取的结构化结果，请重试或手动编辑",
      o.length,
      "JSON 对象未完整闭合或缺少对象",
    );
  let c;
  try {
    c = JSON.parse(o);
  } catch (d) {
    let l = d instanceof SyntaxError ? d.message : "",
      u = l.match(/ at position (\d+)(?: \(line \d+ column \d+\))?$/u),
      f = l.startsWith("Expected ',' or ']'")
        ? "数组分隔符或闭括号错误"
        : l.startsWith("Expected ',' or '}'")
          ? "对象分隔符或闭括号错误"
          : l.startsWith("Expected double-quoted property name")
            ? "对象键格式错误"
            : l.startsWith("Unterminated string")
              ? "字符串未完整闭合"
              : l.startsWith("Unexpected end")
                ? "JSON 未完整闭合"
                : "JSON 结构或值格式错误";
    throw a(
      "模型返回的 JSON 格式不正确，请重试或手动编辑",
      u ? Number(u[1]) : null,
      f,
    );
  }
  if (!c || typeof c != "object" || Array.isArray(c))
    throw new Error("模型结果格式不正确");
  return c;
}
function ho(e) {
  if (!e || typeof e != "object" || Array.isArray(e)) return;
  let t = e,
    n = (c) =>
      Array.isArray(c)
        ? c
            .slice(0, 100)
            .filter((d) => typeof d == "string" && d.trim().length > 0)
            .map((d) => d.trim().slice(0, 80))
        : [],
    s = Array.isArray(t.voiceBindings)
      ? t.voiceBindings.slice(0, 100).flatMap((c) => {
          if (!c || typeof c != "object" || Array.isArray(c)) return [];
          let d = c;
          return typeof d.character == "string" &&
            typeof d.voice == "string" &&
            d.character.trim() &&
            d.voice.trim()
            ? [
                {
                  character: d.character.trim().slice(0, 80),
                  voice: d.voice.trim().slice(0, 300),
                },
              ]
            : [];
        })
      : [],
    r = (c, d) => (typeof t[c] == "string" ? t[c].slice(0, d).trim() : ""),
    i = n(t.characters),
    o = n(t.scenes),
    a = n(t.props);
  if (
    !(
      !i.length &&
      !o.length &&
      !a.length &&
      !r("sceneState", 4e3) &&
      !r("performance", 4e3) &&
      !r("continuity", 4e3) &&
      !r("visualStyle", 4e3)
    )
  )
    return {
      characters: i,
      scenes: o,
      props: a,
      voiceBindings: s,
      ...(t.characterLooks !== void 0
        ? { characterLooks: fr(t.characterLooks) }
        : {}),
      sceneState: r("sceneState", 4e3),
      performance: r("performance", 4e3),
      continuity: r("continuity", 4e3),
      visualStyle: r("visualStyle", 4e3),
      globalRules: r("globalRules", 4e3) || xe,
    };
}
function uc(e, t, n = !1, s = 100, r = {}) {
  let i = ct(e);
  if (!Array.isArray(i.shots))
    throw new Error(
      "模型没有返回分镜列表，请重试或手动添加",
    );
  if (i.shots.length > s)
    throw new Error(
      `模型单次返回超过 ${s} 条分镜，未截断；请分集处理`,
    );
  let o = i.shots.flatMap((a, c) => {
    if (!a || typeof a != "object") return [];
    let d = a,
      l = typeof d.prompt == "string" ? d.prompt.slice(0, 2e4) : "",
      u = typeof d.visual == "string" ? d.visual.slice(0, 3e3) : "",
      f = ho(d.structuredPrompt);
    if (!l && !u && !f && !Array.isArray(d.timeline)) return [];
    let m = Number(d.durationSeconds),
      p = Number.isFinite(m) ? Math.max(1, Math.min(300, Math.round(m))) : t,
      g =
        r.workingTimelineLimit === void 0
          ? void 0
          : Math.max(8, Math.min(150, Math.floor(r.workingTimelineLimit)));
    if (Array.isArray(d.timeline) && d.timeline.length > (g ?? 30))
      throw new Error(
        "模型单镜返回超过 30 个时间段，未截断；请拆成更短分镜重新处理",
      );
    let h = Array.isArray(d.timeline) ? d.timeline : [],
      y = h.flatMap((E, w) => {
        if (!E || typeof E != "object") return [];
        let b = E;
        for (let [A, v] of [
          ["action", 1e3],
          ["dialogue", 1e3],
          ["speaker", 80],
          ["shotSize", 60],
          ["camera", 300],
        ])
          if (typeof b[A] == "string" && b[A].length > v)
            throw new Error(
              `分镜时间段 ${A} 超过 ${v} 字，未截断；请拆细时间段后重新返回`,
            );
        let $ = K(b.continuityState);
        if (
          b.verifiedSourceAction !== void 0 &&
          (typeof b.verifiedSourceAction != "string" ||
            b.verifiedSourceAction.length > 800)
        )
          throw new Error(
            "分镜原文动作格式不正确，未截断；请重新核对本段原文",
          );
        if (
          $ === null ||
          (b.actionContinuation !== void 0 &&
            typeof b.actionContinuation != "boolean")
        )
          throw new Error(
            "分镜开始/结束状态格式不正确，请修正后重新返回；原分镜未被替换",
          );
        let I = Number(b.startSeconds),
          x = Number(b.endSeconds);
        if (
          n &&
          (!Number.isFinite(I) ||
            !Number.isFinite(x) ||
            I < 0 ||
            x <= I ||
            x > p ||
            Math.round(x * 10) <= Math.round(I * 10))
        ) {
          let A =
              Number.isFinite(I) && Number.isFinite(x)
                ? `${I}→${x}`
                : "非有限时间数值",
            v = `第 ${c + 1} 镜第 ${w + 1} 段时间区间 ${A} 无效；结束时间必须大于开始时间，且位于本镜时长内，请重新生成完整当前段，不能删除原行；原分镜未被替换`;
          throw Object.assign(new Error(v), {
            code: "INVALID_TIMELINE",
            correctionHint: v,
          });
        }
        let k = typeof b.shotSize == "string" ? b.shotSize.slice(0, 60) : "",
          R = typeof b.camera == "string" ? b.camera.slice(0, 300) : "",
          P = typeof b.action == "string" ? b.action.slice(0, 1e3) : "",
          T = r.allowDirector15Pace ? dt(b.director15Pace) : void 0;
        return !Number.isFinite(I) ||
          !Number.isFinite(x) ||
          I < 0 ||
          x <= I ||
          x > p ||
          !k ||
          !R ||
          !P
          ? []
          : [
              {
                startSeconds: Math.round(I * 10) / 10,
                endSeconds: Math.round(x * 10) / 10,
                shotSize: k,
                camera: R,
                action: P,
                dialogue:
                  typeof b.dialogue == "string"
                    ? b.dialogue.slice(0, 1e3)
                    : void 0,
                speaker:
                  typeof b.speaker == "string"
                    ? b.speaker.trim().slice(0, 80)
                    : void 0,
                ...(T ? { director15Pace: T } : {}),
                ...($ ? { continuityState: $ } : {}),
                ...(b.verifiedSourceAction !== void 0
                  ? { verifiedSourceAction: b.verifiedSourceAction }
                  : {}),
                ...(b.actionContinuation !== void 0
                  ? { actionContinuation: b.actionContinuation }
                  : {}),
              },
            ];
      }),
      S = h.length && y.length !== h.length ? [] : y;
    if (n) {
      if (
        !f ||
        !f.scenes.length ||
        !f.sceneState ||
        !f.performance ||
        !f.continuity ||
        !f.visualStyle
      )
        throw new Error(
          "模型未返回完整的结构化分镜，请重新推理；原分镜未被替换",
        );
      if (
        !r.allowSceneCuts &&
        (f.scenes.length !== 1 ||
          (typeof d.sceneName == "string" &&
            d.sceneName.trim() &&
            d.sceneName.trim() !== f.scenes[0])) &&
        !mr({
          sceneName: typeof d.sceneName == "string" ? d.sceneName : "",
          structuredPrompt: f,
          timeline: S,
        })
      )
        throw new Error(
          "每条分镜必须对应同一个唯一场景，转场请另起分镜；原分镜未被替换",
        );
      if (
        p !== t ||
        S.length < 1 ||
        S.length > (g ?? (t <= 15 ? 8 : 10)) ||
        S[0].startSeconds !== 0 ||
        S.at(-1)?.endSeconds !== p ||
        S.some((w, b) => b > 0 && w.startSeconds !== S[b - 1].endSeconds)
      )
        throw new Error(
          "模型返回的时间轴不连续或与目标时长不符，请重新推理；原分镜未被替换",
        );
      let E = new Set([
        ...f.characters,
        ...f.voiceBindings.map((w) => w.character),
      ]);
      if (S.some((w) => w.dialogue && (!w.speaker || !E.has(w.speaker))))
        throw new Error(
          "模型返回的台词缺少有效说话人，请重新推理；原分镜未被替换",
        );
      if (f.characters.length && !f.voiceBindings.length)
        throw new Error(
          "模型返回的角色缺少声线绑定，请重新推理；原分镜未被替换",
        );
      f.globalRules = xe;
    }
    return [
      {
        title: typeof d.title == "string" ? d.title.trim().slice(0, 120) : "",
        sceneName:
          typeof d.sceneName == "string" ? d.sceneName.trim().slice(0, 80) : "",
        visual:
          typeof d.visual == "string"
            ? u
            : S.map((E) => E.action)
                .join(
                  `
`,
                )
                .slice(0, 3e3),
        dialogue:
          typeof d.dialogue == "string"
            ? d.dialogue.slice(0, 2e3)
            : S.flatMap((E) => (E.dialogue ? [E.dialogue] : []))
                .join(
                  `
`,
                )
                .slice(0, 2e3),
        prompt: l,
        durationSeconds: p,
        timeline: S,
        structuredPrompt: f,
      },
    ];
  });
  if (!o.length)
    throw new Error(
      "模型没有生成有效分镜，请重试或手动添加",
    );
  return o;
}
var zt = { duration: 15, timingMode: "fixed", density: "relaxed" };
var Sr =
    "视频禁止生成字幕、禁止添加水印、禁止出现logo、禁止出现背景音乐；";
function yr(e, t = []) {
  let n = t
    .flatMap((s) =>
      [s.name, ...(s.aliases ?? [])]
        .filter(Boolean)
        .map((r) => ({ label: r, name: s.name })),
    )
    .sort((s, r) => r.label.length - s.label.length);
  return [...e.matchAll(/@/g)].map((s) => {
    let r = e.slice(s.index + 1),
      i = n.filter(
        (l) =>
          r.startsWith(l.label) &&
          /^(?:$|[\s，,、；;：:→。！？“”"【】（）()｜|\-]|(?:台词|语音|电话音|画外音)(?=$|[\s：:【】（）()])|在|的|从|将|把|拿|放|手|身|走|站|坐|抬|看|说|转|点|接|推|递|穿|抱|低|回|扶|打开|关闭)/.test(
            r.slice(l.label.length),
          ),
      ),
      o = [
        ...new Set(
          i
            .filter((l) => l.label.length === i[0]?.label.length)
            .map((l) => l.name),
        ),
      ],
      a = (
        r.match(/^[^@\s，,、；;：:→。！？“”"【】（）()｜|\[\]]{1,40}/)?.[0] ??
        ""
      ).replace(/台词.*$|(?:在|位于|放在|拿着|手持).*$/, ""),
      c = n.filter((l) => r.startsWith(l.label)),
      d = [
        ...new Set(
          c
            .filter((l) => l.label.length === c[0]?.label.length)
            .map((l) => l.name),
        ),
      ];
    return {
      name: o.length === 1 ? o[0] : null,
      candidate: a || r.slice(0, 12),
      knownPrefix: !o.length && d.length === 1 ? c[0].label : void 0,
      offset: s.index,
      line: e.slice(0, s.index).split(`
`).length,
    };
  });
}
function xo(e, t) {
  return e.match(new RegExp("^" + t + "[：:]([^\\n]*)", "m"))?.[1] ?? "";
}
function kn(e, t, n) {
  let s = xo(e, t),
    r = yr(s, n);
  return [
    ...new Set(
      r
        .filter(
          (i) =>
            t !== "人物" ||
            !/[（(][^）)]*(?:电话音|画外音|不入画|仅声音)/.test(
              s.slice(i.offset).split(/[,，、；;]/)[0],
            ),
        )
        .flatMap((i) => (i.name ? [i.name] : n ? [] : [i.candidate])),
    ),
  ];
}
function _s(e) {
  let t =
    /^[ \t]*(?:[【\[]\s*@[^\n】\]]+?\s*(?:台词|语音|电话音|画外音)\s*[】\]]|@[^\n：:【】\[\]（）()]+?(?:台词|语音|电话音|画外音))\s*(?:[（(][^）)\n]*[）)])?\s*[：:]\s*[“"]([^\n]*)[”"][ \t\r]*$/gm;
  return [...e.matchAll(t)]
    .map((n) => n[1])
    .join("")
    .replace(/[\s\p{P}\p{S}]/gu, "").length;
}
function bo(e, t) {
  let n =
      e.lastIndexOf(
        `
`,
        t - 1,
      ) + 1,
    s = e.indexOf(
      `
`,
      t,
    ),
    r = s < 0 ? e.length : s,
    i = n,
    o = r,
    a = [];
  for (let c = n; c < r; c++) {
    let d = e[c];
    if (
      (d === "“" || d === "‘"
        ? a.push(d === "“" ? "”" : "’")
        : d === a.at(-1) && e[c - 1] !== "\\"
          ? a.pop()
          : d === '"' && e[c - 1] !== "\\" && a.push('"'),
      !a.length && /[。！？!?；;]/.test(d))
    )
      if (c < t) i = c + 1;
      else {
        o = c;
        break;
      }
  }
  return e.slice(i, o).trimStart();
}
function Ve(e, t, n) {
  let s = n ?? zt,
    r = !!(
      s.promptTemplate &&
      (s.promptTemplateRevision === 2 ||
        s.promptTemplateRevision === 3 ||
        s.promptTemplateRevision === 4)
    ),
    i = r ? 5.5 : 4.2,
    a = [
      {
        name: "人物、场景、物品及声线",
        re: /^\[出镜角色-物品-场景\]：/m,
      },
      {
        name: "素材与场景状态",
        re: /^(?:【素材与场景状态】|素材与场景状态[：:]?[ \t]*$)/m,
      },
      { name: "镜头序列", re: /^[ \t]*[｜|]镜头\s*\d+[｜|]/m },
      { name: "表演", re: /^(?:【表演】|表演[：:]?[ \t]*$)/m },
      {
        name: "关键锁定",
        re: /^(?:【关键锁定】|关键锁定[：:]?[ \t]*$)/m,
      },
      {
        name: "视觉风格",
        re: /^(?:【视觉风格】|视觉风格[：:]?[ \t]*$)/m,
      },
      {
        name: "全局执行规则",
        re: /^(?:【全局执行规则】|全局执行规则[：:])/m,
      },
    ].map((w) => ({ ...w, index: e.search(w.re) })),
    c = a
      .filter((w) => w.index < 0)
      .map((w) =>
        w.name ===
        "人物、场景、物品及声线"
          ? "无法识别分镜起始标记"
          : "缺少【" + w.name + "】区块",
      );
  a[0].index > 0 &&
    e.slice(0, a[0].index).trim() &&
    c.push(
      "起始标记前有额外内容，已保留在原文与编辑稿中",
    );
  let d = a.filter((w) => w.index >= 0).sort((w, b) => w.index - b.index);
  a.filter((w) => w.index >= 0).some((w, b) => w !== d[b]) &&
    c.push(
      "区块顺序与规定格式不同",
    );
  let l = d.map((w, b) => ({
    name: w.name,
    text: e.slice(w.index, d[b + 1]?.index ?? e.length),
  }));
  d.length &&
    d[0].index > 0 &&
    e.slice(0, d[0].index).trim() &&
    l.unshift({
      name: "未识别头部原文",
      text: e.slice(0, d[0].index),
    });
  for (let w of [
    "人物",
    "场景",
    "物品",
    "角色-声线绑定",
  ])
    new RegExp("^" + w + "[：:]", "m").test(e) ||
      c.push("顶部缺少" + w);
  let u = l.find((w) => w.name === "镜头序列")?.text ?? "",
    f = [...u.matchAll(/^[ \t]*[｜|]镜头\s*\d+[｜|]([^\n]*)/gm)],
    m = [];
  for (let [w, b] of f.entries()) {
    r &&
      !/^\s*\d+(?:\.\d+)?\s*[-–—~～至]\s*\d+(?:\.\d+)?\s*秒\s*[｜|]/.test(
        b[1],
      ) &&
      c.push(
        `内部镜头${w + 1}秒单位格式待核对：时间必须写为“起始数值–结束数值秒”，可用小数且必须实际输出中文“秒”；原回复保留，不因补单位改变原有排期。`,
      );
    let $ =
      /^\s*(\d+(?:\.\d+)?)\s*(?:秒|s)?\s*[-–—~～至]\s*(\d+(?:\.\d+)?)\s*(?:秒|s)?\s*[｜|]/i.exec(
        b[1],
      );
    if (!$) {
      c.push(
        "内部镜头" +
          (w + 1) +
          "时间轴无法识别",
      );
      continue;
    }
    let I = Number($[1]),
      x = Number($[2]);
    (x <= I &&
      c.push(
        "内部镜头" +
          (w + 1) +
          "时间倒序或为零",
      ),
      (I < 0 || x > s.duration) &&
        c.push(
          "内部镜头" +
            (w + 1) +
            `超出0–${s.duration}秒`,
        ),
      w === 0 &&
        I !== 0 &&
        c.push(
          "首个内部镜头没有从0秒开始",
        ),
      m.length &&
        I !== m.at(-1).end &&
        c.push(
          "内部镜头" +
            (w + 1) +
            (I < m.at(-1).end
              ? "与前镜重叠"
              : "与前镜存在时间缺口"),
        ),
      m.push({ start: I, end: x }));
    let k = u.slice(b.index + b[0].length, f[w + 1]?.index ?? u.length),
      R = _s(k),
      P = R / i;
    x > I &&
      P > x - I &&
      c.push(
        `镜头${w + 1}对白容量待审阅：${R}字，按${i}字/秒文本估算约${P.toFixed(1)}秒，当前分配${x - I}秒（多说话人相加，未计停顿动作，非实测配音）`,
      );
  }
  s.timingMode === "fixed" &&
    m.length &&
    m.at(-1).end !== s.duration &&
    c.push(`末镜没有结束于${s.duration}秒`);
  let p =
    e.trimEnd().endsWith(Sr) ||
    !!(
      n &&
      /视频禁止生成字幕、禁止添加水印、禁止出现logo、禁止出现背景音乐；[ \t]*台词必须逐字完整说出，不得省略、跳句或截断[。；;]?$/.test(
        e.trimEnd(),
      )
    );
  p ||
    c.push(
      "缺少完整结束规则，可能尚未写完",
    );
  let g = {
      characters: kn(e, "人物", t?.characters),
      scenes: kn(e, "场景", t?.scenes),
      props: kn(e, "物品", t?.props),
    },
    h = kn(e, "角色-声线绑定", t?.characters);
  (f.length < (n ? 1 : 2) &&
    c.push(
      "独立镜头不足2个；连续推镜或嵌套文字不计作独立镜头",
    ),
    /^\s*镜头\d+[（(]/m.test(u) &&
      c.push(
        "镜头序列包含嵌套镜头；应各自使用独立标题和时间范围",
      ));
  let y = _s(u),
    S = y / i;
  S > s.duration &&
    c.push(
      `对白容量待审阅：${y}字，按${i}字/秒文本估算约${S.toFixed(1)}秒（多说话人相加，未计停顿动作，非实测配音），超过${s.duration}秒`,
    );
  let E = l.find((w) => w.name === "关键锁定")?.text ?? "";
  if (
    (/或即将|手中或口袋|手里或|可能在/.test(E) &&
      c.push(
        "关键锁定的结束状态不确定，请核对具体状态",
      ),
    t)
  ) {
    let w = [...t.characters, ...t.scenes, ...t.props];
    for (let I of yr(e, w))
      I.name ||
        c.push(
          I.knownPrefix
            ? `第${I.line}行引用边界待确认：@${I.knownPrefix} 后未分隔；请核对“@${I.candidate}”，未据此前缀自动关联素材`
            : `第${I.line}行待确认引用：@${I.candidate}；未自动创建素材`,
        );
    let b = e.indexOf(u),
      $ = a.find(
        (I) => I.name === "素材与场景状态",
      ).index;
    for (let I of yr(e, t.characters))
      if (I.name && I.offset > $ && !g.characters.includes(I.name)) {
        let x = bo(e, I.offset);
        if (/^(?:本段)?(?:不演出|不要演出|不得演出|禁止演出)/.test(x)) continue;
        let k = e.slice(I.offset + 1).split(/[@\n。！？!?；;]/, 1)[0];
        if (
          /(?:电话音|画外音|电话里|仅声音|仅声线)/.test(k) ||
          (/台词/.test(k) && h.includes(I.name))
        )
          continue;
        I.offset >= b &&
          !/提及|想起|照片|录音/.test(x) &&
          c.push(
            `第${I.line}行正文引用@${I.name}，人物栏未列出；请确认是入画还是画外音`,
          );
      }
  }
  return {
    fields: l,
    warnings: [...new Set(c)],
    hasMarker: a[0].index >= 0,
    hasEnding: p,
    times: m,
    names: g,
    voiceNames: h,
  };
}
var Us = (e) => e.replace(/[\s\p{P}\p{S}]/gu, "").length;
function Er(e, t) {
  let n = Math.max(1, Math.floor((Number.isFinite(t) ? t - 1 : 14) * 5.5)),
    s = [];
  for (let r of e) {
    let i = Array.from(r.text),
      o = 0;
    for (; o < i.length; ) {
      let a = o,
        c = 0,
        d = -1;
      for (; a < i.length; ) {
        let l = i[a],
          u = Us(l);
        if (c + u > n && a > o) break;
        ((c += u),
          a++,
          ((c > 0 && /[，。！？；：,.!?;:\r\n]/u.test(l)) ||
            (!u && d === a - 1)) &&
            (d = a));
      }
      (a < i.length && d > o && (a = d),
        s.push({
          id: s.length + 1,
          speaker: r.speaker,
          text: i.slice(o, a).join(""),
        }),
        (o = a));
    }
  }
  return s;
}
function Ir(e, t, n) {
  let s = [...new Set(n.filter(Boolean))].sort((l, u) => u.length - l.length),
    r = (l) => l.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"),
    i = s.length ? new RegExp(s.map(r).join("|"), "gu") : null,
    o = (l) => new Set(i ? [...l.matchAll(i)].map((u) => u[0]) : []),
    a = (l) => {
      let f = (
          l
            .trim()
            .split(/[。！？!?]/u)
            .filter(Boolean)
            .at(-1)
            ?.trim() ?? ""
        ).replace(/^(?:远处|近处|门外|门口|屋内|屋外)\s*/u, ""),
        m = s.find((g) => f.startsWith(g));
      if (!m || [...o(f)].some((g) => g !== m)) return "";
      let p = f.slice(m.length);
      return !/^(?:慌乱地|急忙|匆忙|快步|缓缓|慢慢)?(?:跑|走|站|坐)/u.test(p) ||
        !/(?:嘴里|口中)(?:喊着|叫着|问着|说道)$/u.test(p) ||
        /被|让|想象|听到|听见|电话|声音|他们|她们|[“”「」『』"]/u.test(p)
        ? ""
        : m;
    },
    c = (l) => {
      let u = l
        .trim()
        .split(/[。！？!?]/u)
        .map((y) => y.trim())
        .filter(Boolean);
      if (u.length !== 2 || !/^[他她](?!们|人)/u.test(u[1])) return "";
      let f = s.find((y) => u[0].startsWith(y));
      if (
        f &&
        [...o(u[0])].every((y) => y === f) &&
        /^从[^。！？]{1,30}(?:跑|走)出/u.test(u[0].slice(f.length)) &&
        /^[他她](?:一把)?(?:把|将)[^，,。！？]{1,12}搂进怀里(?:[，,][^。！？]*)?$/u.test(
          u[1],
        ) &&
        !/母亲|父亲|女孩|男孩|女人|男人|孩子|[“”「」『』"]|被|让|想象|听到|听见/u.test(
          u[0].slice(f.length),
        ) &&
        !/被|让|电话|声音|[“”「」『』"]|[。！？][他她]/u.test(u[1])
      )
        return f;
      if (!/(?:说|说道|问|问道|答|答道|喊|喊道|解释|补充)$/u.test(u[1]))
        return "";
      let m = s.find((y) => u[0].startsWith(y));
      if (!m || [...o(l)].some((y) => y !== m)) return "";
      let p = u[0].slice(m.length),
        g = u[1].slice(1);
      if (
        !/^(?:走|跑|站|坐|蹲|拿|取|放|抬|低|转|停|推|拉|打|翻|端|捧|握|拎|收|看)/u.test(
          p,
        )
      )
        return "";
      let h = p + g;
      return /[“”"「」『』他她]|(?:母亲|父亲|妈妈|爸爸|婆婆|奶奶|爷爷|儿子|女儿|丈夫|妻子|姐姐|妹妹|哥哥|弟弟|女孩|男孩|女人|男人|老人|孩子|朋友|同事|客人|顾客|店员|服务员|路人|对方|有人|别人|众人|电话|听筒|声音|想象|假如|如果|回忆|梦见|听见|听到|转述|被|让)/u.test(
        h,
      )
        ? ""
        : m;
    },
    d = [];
  for (let l of t) {
    let u = { ...l };
    u.speaker || (u.speaker = a(u.head) || c(u.head));
    let f = d.at(-1),
      m = f && !e.slice(f.bodyEnd, u.headStart).trim();
    if (!u.speaker && m && s.includes(f.speaker)) {
      if (/^[他她](?!们|人)/u.test(u.head)) {
        let p = o(f.head + f.text),
          g = o(u.head),
          h = f.head.startsWith(f.speaker) || /^[他她](?!们|人)/u.test(f.head),
          y = /^[他她](?:接着|继续|又|随后继续)(?:说|问|答|道|解释|补充)/u.test(
            u.head,
          ),
          S =
            /(?:您|你)(?:先)?(?:等着|等一下|等一会|稍等)|(?:我来|我现在|我这就)(?:打|拨)(?:个)?电话/u.test(
              f.text,
            ) &&
            /^[他她](?:随即|随后|立刻|马上|便|就)?(?:拨通|拨打|打给|接通)/u.test(
              u.head,
            ),
          E =
            /(?:您|你)(?:先)?(?:试试|尝尝|拿着)|(?:给您|给你)(?:这个|试试|尝尝)/u.test(
              f.text,
            ) &&
            (/^[他她](?:随即|随后|便|就)?(?:递|交)/u.test(u.head) ||
              /^[他她](?:将|把)[^。！？!?]{1,50}(?:递|交|过去)/u.test(u.head));
        h &&
          (y || S || E) &&
          [...p].every((w) => w === f.speaker) &&
          [...g].every((w) => w === f.speaker) &&
          (u.speaker = f.speaker);
      } else if (
        /^(?:电话那头|电话另一头|电话另一端|电话里|电话中|听筒里|听筒中)(?:[，,\s]|$)/u.test(
          u.head,
        ) &&
        /(?:拨通|拨打|打给|接通)/u.test(f.head) &&
        !/(?:没|未|不|准备|打算|计划|想要|假如|如果)[^。！？!?]{0,8}(?:拨通|拨打|打给|接通)/u.test(
          f.head,
        )
      ) {
        let p = s.filter((h) =>
            new RegExp(
              `^${r(h)}[，,]\\s*(?:你|您)(?!们)`,
              "u",
            ).test(f.text.trim()),
          ),
          g = o(f.text);
        p.length === 1 &&
          p[0] !== f.speaker &&
          [...g].every((h) => h === p[0]) &&
          (u.speaker = p[0]);
      }
    }
    d.push(u);
  }
  return d;
}
function xr(e) {
  return (
    !/[“”「」『』"]/u.test(e) &&
    /(?:^|[，,。；;])\s*(?:产品特写|物品特写|场景特写|画面特写|视觉画面|画面内容)\s*$/u.test(
      e,
    )
  );
}
function It(e) {
  return `${e.subject ?? ""}${e.text}`;
}
function ut(e, t) {
  let n = "",
    s = e.replace(/\s+/gu, " ");
  for (let r of s) {
    if (n.length + r.length > t - 1) return n + "…";
    n += r;
  }
  return n;
}
var X = class extends Error {
    constructor(t, n, s) {
      (super(
        ut(
          `原文舞台动作编号不一致：${n}`,
          220,
        ),
      ),
        (this.name = "DramaSourceActionReferenceError"),
        (this.code = t),
        (this.correctionHint = ut(`${n}。${s}`, 600)));
    }
  };
var ze = (e) =>
    /^(?:第[^\s：:]{1,16}[幕场章节]|场景\s*[\d一二三四五六七八九十]|SCENE\b|INT[.\s]|EXT[.\s]|《[^》]+》\s*$)/iu.test(
      e.trim(),
    );
var Ao = (e) =>
    /^(?:人物|角色|场景|道具|素材|背景)(?:介绍|简介|设定|档案|清单|列表)?\s*[：:]\s*$/u.test(
      e.trim(),
    );
function Yt(e) {
  let t = [],
    n = [],
    s = [],
    r = {
      "“": "”",
      "「": "」",
      "『": "』",
      "‘": "’",
      '"': '"',
    },
    i = "",
    o = -1;
  for (let a = 0; a < e.length; a++) {
    let c = e[a];
    if (i) {
      if (c === "\\" && i === '"') {
        a++;
        continue;
      }
      c === i && (n.push({ start: o, end: a + 1 }), (i = ""));
      continue;
    }
    if (r[c]) {
      ((i = r[c]), (o = a));
      continue;
    }
    if (c === "（" || c === "(") s.push({ open: c, start: a });
    else if (c === "）" || c === ")") {
      let d = s.at(-1);
      if (!d || (d.open === "（" ? c !== "）" : c !== ")"))
        throw new X(
          "UNBALANCED_STAGE",
          `原文第 ${a + 1} 个字符附近括号不匹配`,
          "核对原文动作括号和引号，保持完整原句；不能硬截或猜测缺失括号。",
        );
      (s.pop(), s.length || t.push({ start: d.start, end: a + 1 }));
    }
  }
  if (s.length || i)
    throw new X(
      "UNBALANCED_STAGE",
      "原文动作括号或引号没有闭合",
      "请先核对完整原文括号及引号；未改写原文，也未猜测动作边界。",
    );
  return { groups: t, quotes: n };
}
var Ls = (e, t = []) => {
  let n =
    /^(?:母亲|父亲|儿子|女儿|婆婆|儿媳|丈夫|妻子|邻居|店主|老板|同事|助理|经理|角色|男主|女主|\d{1,3}岁(?:左右)?)$/u;
  return e
    .trim()
    .split(/[\/／]/u)
    .every((s) => {
      let r = s.trim();
      return (
        n.test(r) ||
        t.some(
          (i) =>
            r.startsWith(i) && n.test(r.slice(i.length).replace(/^的/u, "")),
        )
      );
    });
};
function br(e) {
  let t = [
      ...e.matchAll(
        /(?:^|\n)\s*([^：:（）()\r\n]{1,30})[（(][^）)\r\n]+[）)]\s*[：:]/gu,
      ),
    ].map((o) => o[1].trim()),
    n = "",
    s = !1,
    r = 0,
    i = !1;
  for (let o of e.split(/(?<=\n)/u)) {
    let a = o.trim(),
      c =
        /^(人物介绍|角色介绍|角色设定|主要人物|人物列表|场景|场景列表|场景设定|道具|道具列表|道具清单|物品|物品清单)\s*[：:]\s*(.*)$/u.exec(
          a,
        );
    if (c) {
      ((n = /^(人物|角色|主要人物)/u.test(c[1]) ? "people" : "assets"),
        (i = !!c[2].trim()),
        (s = !0),
        (r += o.length));
      continue;
    }
    if (!a || (!s && /^《[^》]+》$/u.test(a))) {
      r += o.length;
      continue;
    }
    if (!s) return 0;
    let d = /^([^：:（）()]{1,40})[（(]([^）)]+)[）)]\s*[：:]\s*\S/u.exec(a);
    if (n === "people" && d && Ls(d[2], t)) {
      r += o.length;
      continue;
    }
    if (
      n === "assets" &&
      !i &&
      !/[：:（）()“”「」！？]/u.test(a) &&
      a
        .replace(/[。.]$/u, "")
        .split(/[、，,；;]/u)
        .every((l) => l.trim().length > 0 && l.trim().length <= 40)
    ) {
      ((r += o.length), (i = !0));
      continue;
    }
    return r;
  }
  return 0;
}
function Vs(e, t) {
  let n = /^([^：:（）()\r\n]{1,30})[（(]([\s\S]*)[）)]\s*$/u.exec(e.trim());
  if (n && !Ls(n[2], t)) {
    let s = n[1].trim();
    if (t.includes(s) || /^[\p{L}·]{1,12}$/u.test(s)) return s;
  }
  return st(e, t);
}
function Rr(e, t = []) {
  let n = [],
    s = !1,
    r = e
      .split(/\r?\n/u)
      .some((a) => ze(a) && !/^《[^》]+》\s*$/u.test(a.trim()))
      ? 0
      : br(e),
    i = Yt(e),
    o = /[^\n]*(?:\n|$)/gu;
  for (let a of e.matchAll(o)) {
    if (!a[0]) continue;
    let c = a.index,
      d = a[0].replace(/\r?\n$/u, "");
    ((ze(d) || (r > 0 && c >= r)) && (s = !1), Ao(d) && (s = !0));
    let l = [0];
    for (let u of d.matchAll(
      /(?<=[。！？!?])[\t ]*[^：:（）()。！？!?\r\n]{1,30}(?=[（(])/gu,
    )) {
      let f = c + u.index,
        m = i.groups.find((h) => h.start === f + u[0].length),
        p = u[0].trim(),
        g =
          m &&
          /^[\p{L}·]{1,12}$/u.test(p) &&
          /^\s*[：:]/u.test(e.slice(m.end, c + d.length));
      (t.includes(p) || g) &&
        ![...i.groups, ...i.quotes].some((h) => f >= h.start && f < h.end) &&
        l.push(u.index);
    }
    l.push(d.length);
    for (let u = 1; u < l.length; u++)
      n.push({
        start: c + l[u - 1],
        end: c + l[u],
        text: d.slice(l[u - 1], l[u]),
        profile: s,
      });
  }
  return n;
}
function Et(e, t, n) {
  for (; t < n && /\s/u.test(e[t]); ) t++;
  for (; n > t && /\s/u.test(e[n - 1]); ) n--;
  return { start: t, end: n };
}
function xt(e, t, n) {
  for (let s = t.start; s < t.end; s++)
    if (
      (e[s] === ":" || e[s] === "：") &&
      !n.some((r) => s >= r.start && s < r.end)
    )
      return s;
  return -1;
}
function ko(e, t, n, s) {
  let r = "",
    i = [];
  for (let c = t; c < n; c++) {
    let d = s.find((l) => c >= l.start && c < l.end);
    if (d) {
      c = d.end - 1;
      continue;
    }
    ((r += e[c]), i.push(c));
  }
  let o = r.length - r.trimStart().length,
    a = r.trimEnd().length;
  return { text: r.slice(o, a), offsets: i.slice(o, a) };
}
function To(e, t) {
  let n = t.find((r) => e.startsWith(r));
  if (
    !n ||
    /[（(][^）)]*[）)]\s*$/u.test(e) ||
    /(?:介绍|简介|背景|身份|设定|描述|关系|年龄|性别|职业|备注|风格|履历|档案|清单|列表)$/u.test(
      e,
    )
  )
    return;
  let s = e.slice(n.length).trim();
  if (
    !(
      s &&
      /^(?:的|家|住所|住宅|办公室|公司|医院|卧室|客厅|厨房|书房|房间|门口|电话|手机|声线|照片|服装|外貌|住址|籍贯|身份证|银行卡)/u.test(
        s,
      )
    )
  )
    return n;
}
function $r(e, t, n, s, r, i = !1) {
  let o = [];
  for (let a = 0; a < r.length; a++) {
    let c = r[a];
    if (c.profile || ze(c.text)) continue;
    let d = xt(e, c, [...n, ...s]);
    if (d < 0) continue;
    let l = Et(e, c.start, d),
      u = e.slice(l.start, l.end);
    if (!i && xr(u)) continue;
    let f = Vs(u, t);
    if (f === null) continue;
    let m = c.end;
    if (e.slice(d + 1, m).trim()) {
      let g = n.find(
        (h) => h.start >= d + 1 && h.start < c.end && h.end > c.end,
      );
      g &&
        (m = r.find((h) => h.start <= g.end && h.end >= g.end)?.end ?? g.end);
    } else
      for (
        let g = a + 1;
        g < r.length &&
        !(!r[g].text.trim() || ze(r[g].text) || xt(e, r[g], [...n, ...s]) >= 0);
        g++
      )
        m = r[g].end;
    let p = ko(e, d + 1, m, n);
    o.push({
      head: u,
      headStart: l.start,
      colon: d,
      bodyEnd: m,
      ...p,
      speaker: f,
    });
  }
  return o;
}
function Bs(e, t) {
  return Tn(e, t).map(({ speaker: n, text: s }) => ({ speaker: n, text: s }));
}
function Tn(e, t, n = !1) {
  let { groups: s, quotes: r } = Yt(e),
    i = $r(e, t, s, r, Rr(e, t), n);
  return Ir(e, i, t)
    .filter((o) => o.text.trim())
    .map((o) => ({
      speaker: o.speaker,
      text: o.text.replace(
        /\r\n/gu,
        `
`,
      ),
      headStart: o.headStart,
      bodyEnd: o.bodyEnd,
      offsets: o.offsets.filter(
        (a, c) =>
          !(
            o.text[c] === "\r" &&
            o.text[c + 1] ===
              `
`
          ),
      ),
    }));
}
function wr(e, t, n, s, r = !1) {
  let { groups: i, quotes: o } = Yt(e),
    a = Rr(e, t),
    c = [...new Set(t.filter(Boolean))].sort((R, P) => P.length - R.length),
    d = $r(e, c, i, o, a, r),
    l = Ir(e, d, c).map((R) => R.speaker),
    u = [],
    f = 0;
  for (let R of n) {
    let P = d.findIndex(
      (A, v) =>
        v >= f &&
        (A.text === R.text ||
          A.text.replace(
            /\r\n/gu,
            `
`,
          ) === R.text) &&
        (!R.speaker || A.speaker === R.speaker || l[v] === R.speaker),
    );
    if (P < 0)
      throw new X(
        "SOURCE_ALIGNMENT_ERROR",
        `无法在原文定位“${ut(R.text, 80)}”`,
        "请保持原文、cues 和对白编号来自同一个源块；不能猜测动作与对白的先后位置。",
      );
    let T = d[P];
    (u.push(
      T.text === R.text
        ? T
        : {
            ...T,
            text: R.text,
            offsets: T.offsets.filter(
              (A, v) =>
                !(
                  T.text[v] === "\r" &&
                  T.text[v + 1] ===
                    `
`
                ),
            ),
          },
    ),
      (f = P + 1));
  }
  let m = 0,
    p = [];
  for (let [R, P] of n.entries()) {
    let T = 0;
    for (; T < P.text.length; ) {
      let A = s[m++];
      if (
        !A ||
        A.id !== m ||
        !A.text ||
        A.speaker !== P.speaker ||
        !P.text.startsWith(A.text, T)
      )
        throw new X(
          "SOURCE_ALIGNMENT_ERROR",
          "对白编号与原文 cue 不一致",
          "请复用同源 buildDramaDialogueUnits 结果；逐字保留全部对白和说话人，不猜测文本位置。",
        );
      (p.push({
        unit: A,
        offsets: u[R].offsets.slice(T, T + A.text.length),
        cueIndex: R,
      }),
        (T += A.text.length));
    }
  }
  if (m !== s.length)
    throw new X(
      "SOURCE_ALIGNMENT_ERROR",
      "存在没有对应原文 cue 的对白编号",
      "使用同源 cue 与 dialogueUnits，不保留上一源块的编号。",
    );
  let g = [],
    h = [],
    y = [],
    S = (R, P) => {
      let T = R.trim().replace(/^@/u, ""),
        A = P && T.startsWith(P) ? T.slice(P.length).trim() : T,
        v = Yt(A).quotes.reduce(
          (D, N) =>
            D.slice(0, N.start) + " ".repeat(N.end - N.start) + D.slice(N.end),
          A,
        );
      return /(?:(?:说|讲|念)完[^，,。！？；;\r\n]*(?:之后|后)|(?:最后一句|台词)结束后)/u.test(
        v,
      );
    };
  function E(R, P, T, A) {
    let v = Et(e, R, P);
    ((R = v.start), (P = v.end));
    let D = e.slice(R, P);
    if (!D.trim()) return;
    let N = A === void 0 ? void 0 : u[A].offsets[0],
      C = N !== void 0 && P <= N && S(D, T);
    g.push({
      start: R,
      end: P,
      text: D,
      subject: T,
      cueIndex: A,
      ...(C ? { phase: "end" } : {}),
      orderAt: C ? (u[A].offsets.at(-1) ?? u[A].bodyEnd) + 1.1 : R,
    });
  }
  for (let [R, P] of u.entries()) {
    let T = c.includes(P.speaker) || Vs(P.head, c) ? P.speaker : To(P.head, c);
    if (T && P.head !== T) {
      let A = Et(e, P.headStart, P.colon);
      (y.push(A), E(A.start, A.end, void 0, R));
    }
  }
  for (let R of i) {
    if (y.some((C) => R.start >= C.start && R.end <= C.end)) continue;
    let P = a.find((C) => R.start >= C.start && R.start <= C.end);
    if (!P || P.profile || ze(P.text)) continue;
    let T = u.findIndex((C) => R.start > C.colon && R.end <= C.bodyEnd);
    if (T >= 0) {
      let C = c.includes(u[T].speaker) ? u[T].speaker : void 0;
      E(R.start + 1, R.end - 1, C, T);
      continue;
    }
    let A = e.slice(P.start, R.start).trim(),
      v = /^(.*?)[:：]\s*$/u.exec(A),
      D = v && c.includes(v[1].trim()) ? v[1].trim() : void 0,
      N = e
        .slice(P.start, R.start)
        .replace(/[（(][\s\S]*[）)]/gu, "")
        .trim();
    !A || !N || D
      ? E(R.start + 1, R.end - 1, D)
      : xt(e, P, [...i, ...o]) >= 0 &&
        h.push({
          text: e.slice(R.start + 1, R.end - 1),
          sourceStart: R.start + 1,
          sourceEnd: R.end - 1,
          reason: "unlocated-inline-stage",
        });
  }
  let w = [...i, ...o],
    b = (R) => w.find((P) => R >= P.start && R < P.end),
    $ = (R, P) => {
      let T = R,
        A = (v) => {
          let D = Et(e, T, v);
          (E(D.start, D.end), (T = v));
        };
      for (let v = R; v < P; v++) {
        let D = b(v);
        if (D) {
          v = D.end - 1;
          continue;
        }
        if (!/[。！？；;\n]/u.test(e[v])) continue;
        let N = v + 1;
        for (; N < P && /[。！？；;]/u.test(e[N]) && !b(N); ) N++;
        (A(N), (v = N - 1));
      }
      A(P);
    };
  for (let R = 0; R < a.length; R++) {
    let P = a[R],
      T = P.text.trim(),
      A = xt(e, P, [...i, ...o]),
      v = !r && A >= 0 && xr(e.slice(P.start, A));
    if (
      !T ||
      P.profile ||
      ze(T) ||
      u.some((C) => P.start > C.colon && P.start < C.bodyEnd) ||
      i.some((C) => P.start >= C.start && P.start < C.end) ||
      (A >= 0 && !v) ||
      /^[（(]/u.test(T) ||
      /^人物介绍/u.test(T)
    )
      continue;
    let D = Et(e, P.start, P.end),
      N = D.end;
    for (; R + 1 < a.length; ) {
      let C = a[R + 1];
      if (
        !b(C.start) &&
        (!C.text.trim() ||
          C.profile ||
          ze(C.text) ||
          xt(e, C, w) >= 0 ||
          /^[（(]/u.test(C.text.trim()))
      )
        break;
      ((N = Et(e, C.start, C.end).end), R++);
    }
    for (let C = g.length - 1; C >= 0; C--)
      g[C].start >= D.start && g[C].end <= N && g.splice(C, 1);
    $(D.start, N);
  }
  g.sort((R, P) => R.start - P.start);
  let I = g.map((R, P) => ({
      id: P + 1,
      text: R.text,
      sourceStart: R.start,
      sourceEnd: R.end,
      ...(R.subject && !c.some((T) => R.text.trimStart().startsWith(T))
        ? { subject: R.subject }
        : {}),
      ...(R.phase ? { phase: R.phase } : {}),
    })),
    x = [],
    k = g.map((R, P) => ({ kind: "action", id: P + 1, at: R.orderAt }));
  for (let { unit: R, offsets: P, cueIndex: T } of p) {
    let A = new Set([0, R.text.length]);
    for (let D of g)
      if (D.cueIndex === T && D.phase !== "end") {
        let N = P.filter((C) => C < D.start).length;
        N > 0 && N < R.text.length && A.add(N);
      }
    let v = [...A].sort((D, N) => D - N);
    for (let D = 1; D < v.length; D++) {
      let N = v[D - 1],
        C = v[D],
        Y = x.length + 1;
      (x.push({ id: Y, speaker: R.speaker, text: R.text.slice(N, C) }),
        k.push({ kind: "dialogue", id: Y, at: P[N] }));
    }
  }
  return (
    k.sort((R, P) => R.at - P.at),
    {
      actionUnits: I,
      sourceOrder: k.map(({ kind: R, id: P }) => ({ kind: R, id: P })),
      dialogueUnits: x,
      source: e,
      omittedStages: h,
    }
  );
}
function Zt(e) {
  return (
    e.imageUrl?.trim() ||
    e.referenceImages?.find((t) => !!t?.trim())?.trim() ||
    ""
  );
}
function Rt(e) {
  return ["characters", "scenes", "props"].flatMap((t) =>
    e[t].map((n) => ({ kind: t, item: n, source: "automatic" })),
  );
}
function en(e, t) {
  let n = new Set(t.linkedAssetIds ?? []),
    s = new Set(t.excludedAssetIds ?? []),
    r = new Set(t.automaticAssetIds ?? Mr(e, t));
  return Rt(e)
    .filter(({ item: i }) =>
      s.has(i.id) ? !1 : n.has(i.id) ? !0 : r.has(i.id),
    )
    .map((i) => ({ ...i, source: n.has(i.item.id) ? "manual" : "automatic" }));
}
function Mr(e, t) {
  if (t.verbatim) {
    let i = Ve(t.prompt ?? "", e).names;
    return Rt(e)
      .filter(({ kind: o, item: a }) => i[o].includes(a.name))
      .map(({ item: o }) => o.id);
  }
  if (t.framePlan) {
    let i = t.framePlan.frame;
    return [
      ...new Set([
        ...i.appearanceBindings.map((o) => o.variantId),
        i.sceneId,
        ...i.propIds,
      ]),
    ];
  }
  let n = (i) => i.trim().replace(/^@/, "").toLocaleLowerCase();
  if (t.structuredPrompt) {
    let i = {
      characters: new Set(
        t.structuredPrompt.characters.map((o) =>
          n(
            t.structuredPrompt.characterLooks?.find(
              (a) => n(a.character) === n(o),
            )?.assetName ?? o,
          ),
        ),
      ),
      scenes: new Set(t.structuredPrompt.scenes.map(n)),
      props: new Set(t.structuredPrompt.props.map(n)),
    };
    return Rt(e)
      .filter(({ kind: o, item: a }) => i[o].has(n(a.name)))
      .map(({ item: o }) => o.id);
  }
  let s = [t.prompt, t.visual, t.dialogue]
      .filter(Boolean)
      .join(
        `
`,
      )
      .toLocaleLowerCase(),
    r = n(t.sceneName);
  return Rt(e)
    .filter(({ kind: i, item: o }) => {
      let a = n(o.name);
      return !!(
        a &&
        ((i === "scenes" && r === a) ||
          (a.length >= 2 && s.includes(a)) ||
          s.includes(`@${a}`))
      );
    })
    .map(({ item: i }) => i.id);
}
var ri = ["characters", "scenes", "props"];
var Se = (e) => e.trim().replace(/^@/, "").toLocaleLowerCase();
var Dn = (e) => e.trim().replace(/^@/, "");
var Ho = (e) => e.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
function si(e, t = e.storyboards ?? []) {
  let n = Rt(e),
    s = new Map(n.map((c) => [c.item.id, c])),
    r = new Map(),
    i = new Map(),
    o = [];
  for (let c of t) {
    let d = en(e, c),
      l = new Set(d.map((S) => S.item.id)),
      u = new Set(c.excludedAssetIds ?? []),
      f = [
        ...new Set([
          ...(c.automaticAssetIds ?? []),
          ...(c.linkedAssetIds ?? []),
        ]),
      ].filter((S) => !s.has(S));
    for (let S of f)
      o.push({
        shotId: c.id,
        assetId: S,
        source: c.linkedAssetIds?.includes(S) ? "manual" : "automatic",
      });
    let m = new Set(),
      p = (S, E, w, b) => {
        let $ = Dn(E);
        if (!$) return;
        let I =
            S === "characters"
              ? [
                  ...new Set(
                    (c.structuredPrompt?.characterLooks ?? [])
                      .filter((q) => Se(q.character) === Se($))
                      .map((q) => Dn(q.assetName))
                      .filter(Boolean),
                  ),
                ]
              : [],
          x = I[0] || $;
        m.add(`${S}:${Se(x)}`);
        let k = b ? [b] : e[S].filter((q) => Se(q.name) === Se(x)),
          R = k.filter((q) => l.has(q.id));
        !b && R.length === 1 && (k = R);
        let P = k.length > 1 || I.length > 1,
          T = P ? void 0 : k[0],
          A = (c.structuredPrompt?.[S] ?? []).map((q) => {
            let F =
              S === "characters"
                ? c.structuredPrompt?.characterLooks?.find(
                    (Be) => Se(Be.character) === Se(q),
                  )
                : void 0;
            return Se(F?.assetName || q);
          }),
          v =
            w !== "linked" && !T && !P && c.automaticAssetIds !== void 0
              ? d.filter((q) => q.kind === S && !A.includes(Se(q.item.name)))
              : [],
          D = !!(T && !l.has(T.id) && f.length),
          N = !T && !P && !!(f.length || v.length),
          C = T ? `${S}:id:${T.id}` : `${S}:name:${Se(x)}`,
          Y = r.get(C) ?? {
            key: C,
            kind: S,
            name: $,
            assetName: x,
            ...(T ? { assetId: T.id, asset: T } : {}),
            candidateIds: k.length
              ? k.map((q) => q.id)
              : v.map((q) => q.item.id),
            status: P
              ? "ambiguous"
              : N
                ? "binding-conflict"
                : T
                  ? "ready"
                  : "missing-asset",
            evidence: [],
            shotIds: [],
            linkedShotIds: [],
            unlinkedShotIds: [],
            excludedShotIds: [],
            blockedShotIds: [],
            missingImage: !!(T && !Zt(T)),
          };
        if (
          (Y.shotIds.includes(c.id) || Y.shotIds.push(c.id),
          Y.evidence.some((q) => q.shotId === c.id && q.source === w) ||
            Y.evidence.push({
              shotId: c.id,
              shotTitle: c.title,
              source: w,
              excerpt:
                w === "linked" ? x : `${$}${x !== $ ? ` → ${x}` : ""}`,
            }),
          T)
        ) {
          let q = u.has(T.id)
            ? Y.excludedShotIds
            : D
              ? Y.blockedShotIds
              : l.has(T.id)
                ? Y.linkedShotIds
                : Y.unlinkedShotIds;
          q.includes(c.id) || q.push(c.id);
        } else
          N && !Y.blockedShotIds.includes(c.id) && Y.blockedShotIds.push(c.id);
        r.set(C, Y);
      };
    if (c.structuredPrompt) {
      for (let S of ri) for (let E of c.structuredPrompt[S]) p(S, E, S);
      !c.structuredPrompt.scenes.length &&
        c.sceneName.trim() &&
        p("scenes", c.sceneName, "sceneName");
    } else c.sceneName.trim() && p("scenes", c.sceneName, "sceneName");
    for (let { kind: S, item: E } of d)
      m.has(`${S}:${Se(E.name)}`) || p(S, E.name, "linked", E);
    if (!c.structuredPrompt) continue;
    let g = [
        c.structuredPrompt.sceneState,
        ...(c.timeline?.length ? c.timeline.map((S) => S.action) : [c.visual]),
      ]
        .filter(Boolean)
        .join(
          `
`,
        )
        .replace(/“[^”]*”|「[^」]*」|『[^』]*』|"(?:[^"\\]|\\.)*"/g, ""),
      h = n.filter(
        ({ kind: S, item: E }) =>
          S !== "characters" && E.name.trim().length >= 2,
      ),
      y = [
        ...new Set([
          ...h.map(({ item: S }) => Dn(S.name)),
          ...ri.flatMap((S) => c.structuredPrompt[S].map(Dn)),
        ]),
      ]
        .filter(Boolean)
        .sort((S, E) => E.length - S.length);
    if (y.length)
      for (let S of g.matchAll(
        new RegExp(`@?(${y.map(Ho).join("|")})`, "gu"),
      )) {
        let E = S[1],
          w = S.index ?? 0,
          b =
            Math.max(
              g.lastIndexOf("。", w),
              g.lastIndexOf("；", w),
              g.lastIndexOf(
                `
`,
                w,
              ),
            ) + 1,
          $ = g.slice(w).search(/[。；\n]/),
          I = g.slice(b, $ < 0 ? g.length : w + $).trim();
        if (
          /(?:下一(?:幕|场|镜)|后续|将会|未来|回忆|想象|未(?:出镜|出现)|画外|照片(?:中|里|上))/.test(
            I,
          )
        )
          continue;
        let x = h.filter((A) => Se(A.item.name) === Se(E));
        if (x.length !== 1) continue;
        let { kind: k, item: R } = x[0];
        if (k === "characters" || m.has(`${k}:${Se(R.name)}`)) continue;
        let P = `${k}:${R.id}`,
          T = i.get(P) ?? {
            kind: k,
            name: R.name,
            assetId: R.id,
            evidence: [],
          };
        (T.evidence.some((A) => A.shotId === c.id && A.excerpt === I) ||
          T.evidence.push({
            shotId: c.id,
            shotTitle: c.title,
            source: "action",
            excerpt: I,
          }),
          i.set(P, T));
      }
  }
  let a = [...r.values()];
  for (let c of a)
    !c.asset ||
      c.status === "ambiguous" ||
      (c.status = c.excludedShotIds.length
        ? "excluded"
        : c.blockedShotIds.length
          ? "binding-conflict"
          : c.missingImage
            ? "missing-image"
            : c.unlinkedShotIds.length
              ? "unlinked"
              : "ready");
  return {
    entries: a,
    missingAssets: a.filter((c) => c.status === "missing-asset"),
    missingImages: a.filter((c) => c.missingImage),
    unlinked: a.filter((c) => c.unlinkedShotIds.length > 0),
    excluded: a.filter((c) => c.excludedShotIds.length > 0),
    ambiguous: a.filter((c) => c.status === "ambiguous"),
    bindingConflicts: a.filter((c) => c.blockedShotIds.length > 0),
    candidates: [...i.values()],
    staleLinks: o,
    ready: a.every((c) => c.status === "ready") && o.length === 0,
  };
}
function ai(e) {
  return {
    characters: [],
    scenes: e ? [e] : [],
    props: [],
    voiceBindings: [],
    sceneState: e ? `场景：@${e}` : "",
    performance: "",
    continuity: "",
    visualStyle: "",
    globalRules: xe,
  };
}
function tn(e) {
  if (e.verbatim) return e.prompt ?? "";
  if (e.framePlan) return e.framePlan.generatedPrompt ?? e.prompt ?? "";
  let t = gn(e.prompt)
    ? pn
    : _e(e.prompt)
      ? mn
      : e.prompt?.startsWith(Ye)
        ? Je
        : void 0;
  if (e.structuredPrompt) {
    let s = Kt({ ...e, prompt: "" }, t);
    return e.timeline?.length
      ? s
      : [
          s,
          e.visual
            ? `【画面】
${e.visual}`
            : "",
          e.dialogue
            ? `【台词 / 旁白】
${e.dialogue}`
            : "",
        ].filter(Boolean).join(`

`);
  }
  if (e.timeline?.length)
    return Kt({ ...e, prompt: "", structuredPrompt: ai(e.sceneName) }, t);
  if (!e.sceneName && !e.visual && !e.dialogue) return "";
  let n = [
    `场景：${e.sceneName ? `@${e.sceneName}` : "未指定"}`,
    `时长：${e.durationSeconds} 秒`,
  ];
  return (
    e.visual && n.push("", "【画面】", e.visual),
    e.dialogue &&
      n.push("", "【台词 / 旁白】", e.dialogue),
    n.push("", "全局执行规则：", xe),
    n.join(`
`)
  );
}
function nn(e) {
  return e.verbatim ? !0 : typeof e.prompt == "string" && e.prompt !== tn(e);
}
function Pl(e, t) {
  let n = (f) => f.replace(/\s/gu, ""),
    s = e.dialogueUnits.map((f) => n(f.text)).join(""),
    r = [],
    i = 0;
  for (let f of e.sourceOrder)
    f.kind === "dialogue"
      ? (i += n(e.dialogueUnits[f.id - 1].text).length)
      : r.push({ unit: e.actionUnits[f.id - 1], spokenAt: i });
  let o = [],
    a = 0,
    c = 0,
    d =
      "按原文动作和对白顺序修正当前镜头，动作仅在所属 start/end 段执行一次；对白续段只保持已成立状态，不能漏动作、提前执行或重复。",
    l = (f) => {
      throw new X("BOUND_SOURCE_MISMATCH", f, d);
    },
    u = (f) => {
      let m = f.verifiedSourceAction;
      if (!m)
        return l(
          "实际动作阶段缺少已核实原文动作",
        );
      let p = "",
        g = a;
      for (
        ;
        g < r.length &&
        ((p +=
          (g > a
            ? `
`
            : "") + It(r[g].unit)),
        p !== m);
        g++
      )
        if (
          !m.startsWith(
            p +
              `
`,
          )
        )
          return l(
            "实际动作与原文下一项不一致，存在漏项、重复或换序",
          );
      if (g >= r.length)
        return l(
          "实际动作超出原文范围",
        );
      let h = r.slice(a, g + 1);
      if (h.some((S) => S.spokenAt !== c))
        return l(
          "原文动作被提前或推迟到其他台词阶段",
        );
      let y =
        h.length === 1
          ? h[0].unit.text
          : e.source.slice(h[0].unit.sourceStart, h.at(-1).unit.sourceEnd);
      if (f.continuityState?.evidence !== y)
        return l(
          "实际动作证据与当前原文编号范围不一致",
        );
      (o.push({ action: m, evidence: y }), (a = g + 1));
    };
  for (let f of t)
    for (let m of f.timeline ?? []) {
      let p = m.continuityState?.changeAt;
      p === "start" && u(m);
      let g = n(m.dialogue ?? "");
      (s.slice(c, c + g.length) !== g &&
        l(
          "整理后的对白不再与原文游标一致",
        ),
        (c += g.length),
        p === "end" && u(m));
    }
  return (
    (a !== r.length || c !== s.length) &&
      l(
        "整理后的分镜未覆盖全部原文动作及对白",
      ),
    o
  );
}
function ca(e, t) {
  return Bs(e, t);
}
var Lr = class extends Error {
  constructor(t) {
    let n = t.expectedSpeaker.slice(0, 80),
      s = t.actualSpeaker.slice(0, 80),
      r = t.expectedContext.slice(0, 100),
      i = t.actualContext.slice(0, 100),
      o =
        t.cueNumber === null
          ? "原文没有对白"
          : `第 ${t.cueNumber} 条对白`,
      a =
        t.kind === "unexpected-dialogue"
          ? "不得新增台词"
          : t.kind === "speaker"
            ? `说话人应为${n ? JSON.stringify(n) : "根据上下文确定的已知人物"}，实际为${JSON.stringify(s)}`
            : "存在漏字、重复、改写或顺序差异",
      c =
        `${o}，去空白后的第 ${t.characterOffset + 1} 个字符附近：${a}。原文片段：${JSON.stringify(r)}；返回片段：${JSON.stringify(i)}。片段仅用于定位，请依据完整 requiredDialogue 修正全部对白，逐字保留标点、顺序和说话人，不要只返回此片段。`.slice(
          0,
          600,
        ),
      d = (u) =>
        u.slice(
          Math.max(0, Math.min(40, t.characterOffset) - 12),
          Math.max(0, Math.min(40, t.characterOffset) - 12) + 28,
        ),
      l =
        t.kind === "speaker"
          ? `说话人应为${n.slice(0, 12) || "已知人物"}，实际为${s.slice(0, 12) || "未填写"}`
          : `说话人：${(n || s).slice(0, 12) || "待确认"}`;
    (super(
      `分镜对白与原文不一致（遗漏、重复、改写或说话人顺序错误）；原分镜未被替换；${o}，${l}。原文：${JSON.stringify(d(r))}；返回：${JSON.stringify(d(i))}`.slice(
        0,
        220,
      ),
    ),
      (this.name = "DramaDialogueMismatchError"),
      (this.kind = t.kind),
      (this.cueNumber = t.cueNumber),
      (this.characterOffset = t.characterOffset),
      (this.expectedSpeaker = n),
      (this.actualSpeaker = s),
      (this.expectedContext = r),
      (this.actualContext = i),
      (this.correctionHint = c));
  }
};
function mi(e, t) {
  return e.slice(Math.max(0, t - 40), t + 60);
}
function Dl(e, t, n) {
  let s = (l) =>
      l
        .map((u, f) => ({
          ...u,
          cueNumber: f + 1,
          text: u.text.replace(/\s/g, ""),
        }))
        .filter((u) => u.text),
    r = s(e),
    i = s(
      t.flatMap((l) =>
        (l.timeline ?? [])
          .filter((u) => u.dialogue)
          .map((u) => ({ speaker: u.speaker ?? "", text: u.dialogue })),
      ),
    ),
    o = r.map((l) => l.text).join(""),
    a = i.map((l) => l.text).join(""),
    c = (l, u) => {
      let f = 0;
      for (let m of l) if (((f += m.text.length), u < f)) return m;
      return l.at(-1);
    },
    d = (l, u, f = c(r, u), m = c(i, u)) =>
      new Lr({
        kind: l,
        cueNumber: f?.cueNumber ?? null,
        characterOffset: u,
        expectedSpeaker: f?.speaker ?? "",
        actualSpeaker: m?.speaker ?? "",
        expectedContext: mi(o, u),
        actualContext: mi(a, u),
      });
  if (!r.length && i.length) throw d("unexpected-dialogue", 0);
  if (r.length) {
    if (o !== a) {
      let p = 0;
      for (; p < o.length && p < a.length && o[p] === a[p]; ) p += 1;
      throw d("text", p);
    }
    let l = new Set(n ?? []),
      u = 0,
      f = 0,
      m = 0;
    for (let p of r) {
      let g = p.text.length;
      for (; g > 0; ) {
        let h = i[u];
        if (
          (p.speaker && p.speaker !== h.speaker) ||
          (!p.speaker && l.size > 0 && !l.has(h.speaker))
        )
          throw d("speaker", m, p, h);
        let y = Math.min(g, h.text.length - f);
        ((g -= y),
          (f += y),
          (m += y),
          f === h.text.length && ((u += 1), (f = 0)));
      }
    }
  }
  for (let l of t)
    for (let u of l.timeline ?? [])
      if (
        (u.dialogue ?? "").replace(/[\s\p{P}\p{S}]/gu, "").length >
        (u.endSeconds - u.startSeconds) * 8 + 1
      )
        throw new Error(
          "台词分配时间过短，请拆到后续镜头，不能删减或加速硬塞；原分镜未被替换",
        );
}
function pi(e) {
  return /^\s*(?:第[一二三四五六七八九十百零\d]+[幕场]|场景\s*[:：]|【场景|\d+[-－]\d+\s|(?:INT|EXT)\.)/i.test(
    e,
  );
}
function da(e) {
  let t = e.search(/[：:]/),
    n = "",
    s = 0;
  for (let r of e.slice(t + 1)) {
    if (r === "（" || r === "(") {
      s += 1;
      continue;
    }
    if ((r === "）" || r === ")") && s) {
      s -= 1;
      continue;
    }
    s || (n += r);
  }
  return n.replace(/[\s\p{P}\p{S}]/gu, "").length;
}
function gi(e) {
  let t = {
      "（": "）",
      "(": ")",
      "【": "】",
      "[": "]",
      "“": "”",
      "「": "」",
      "『": "』",
      '"': '"',
    },
    n = new Set(["”", "」", "』", '"']),
    s = [],
    r = [],
    i = [],
    o = 0,
    a = 0,
    c = "",
    d = () => {
      (i.length && /^[。！？；;\s]*$/.test(e.slice(i.at(-1), o))
        ? (i[i.length - 1] = o)
        : i.push(o),
        (a = o));
    };
  for (let l of e) {
    o += l.length;
    let u = s.at(-1);
    (u && n.has(u.close)
      ? l === u.close && c !== "\\" && s.pop()
      : u && l === u.close
        ? (s.pop(), !s.length && u.standalone && d())
        : t[l]
          ? s.push({
              close: t[l],
              standalone: !s.length && !e.slice(a, o - l.length).trim(),
            })
          : !s.length && /[。！？；;]/.test(l) && d(),
      l ===
        `
` &&
        !s.length &&
        (r.push(o), (a = o)),
      (c = l));
  }
  return { lines: r, actions: i };
}
function ua(e) {
  let t = gi(e).lines;
  t.at(-1) !== e.length && t.push(e.length);
  let n = 0;
  return t
    .map((s) => {
      let r = e.slice(n, s);
      return ((n = s), r);
    })
    .filter(Boolean);
}
function la(e, t) {
  if (e.length <= t) return [e];
  let n = gi(e).actions;
  n.at(-1) !== e.length && n.push(e.length);
  let s = 0,
    r = "",
    i = [];
  for (let o of n) {
    let a = e.slice(s, o);
    ((s = o),
      r.trim() && a.trim() && r.length + a.length > t && (i.push(r), (r = "")),
      (r += a));
  }
  return (r && i.push(r), i);
}
function fa(e, t = 650, n = 1 / 0) {
  let s = [],
    r = "",
    i = 0,
    o = !1,
    a = !1,
    c = () => {
      (s.push(r), (r = ""), (i = 0), (o = !1));
    },
    d = ua(e);
  for (let l = 0; l < d.length; l += 1) {
    let u = d[l];
    if (!u.trim()) {
      r += u;
      continue;
    }
    let f = pi(u);
    f && (a && r.trim() && o && c(), (a = !0));
    let m = !f && /^\s*[^：:\r\n]{1,80}[：:]/.test(u);
    if (m && /^\s*[^：:\r\n]{1,80}[：:]\s*$/.test(u))
      for (; l + 1 < d.length; ) {
        let g = d[l + 1];
        if (!g.trim() || /^\s*[^：:\r\n]+[：:]/.test(g) || pi(g)) break;
        ((u += g), (l += 1));
      }
    let p = m ? [u] : la(u, t);
    for (let g of p) {
      let h = m && Number.isFinite(n) ? da(g) : 0;
      (o && r.trim() && (r.length + g.length > t || i + h > n) && c(),
        (r += g),
        (i += h),
        !f && g.trim() && (o = !0));
    }
  }
  return (r && (!o && s.length ? (s[s.length - 1] += r) : s.push(r)), s);
}
function ma(e) {
  let t = null,
    n = !1,
    s = !1,
    r = !1,
    i = new Set(),
    o = (a) => {
      if (t === "characters") {
        let c =
          /^([^：:（）()\r\n]{1,40})[（(][^）)\r\n]{1,80}[）)]\s*[：:]\s*\S/.exec(
            a,
          );
        if (c) return (i.add(c[1].trim()), !0);
        if (!r) return !1;
        if (
          /^[^：:（）()\r\n]{1,100}[（(](?:仅提及|只提及|未出场|不出场)(?:[，,、](?:仅提及|只提及|未出场|不出场))*[）)][。.]*$/.test(
            a,
          )
        )
          return !0;
        let d = /^([^：:（）()\r\n]{1,20})\s*[：:]\s*(\S.*)$/.exec(a);
        if (!d || i.has(d[1].trim())) return !1;
        let l = d[2].split(/[，,。；;]/)[0];
        if (/[我你您咱俺“”「」！？?!]/.test(l)) return !1;
        let u =
          /^(?:男|女|男性|女性|\d{1,3}岁|性别\s*[:：]|年龄\s*[:：]|职业\s*[:：])/.test(
            l,
          ) ||
          /^.{0,35}(?:人员|服务员|工作人员|医生|医师|护士|教师|老师|学生|司机|记者|厨师|店员|助理|秘书|经理|老板|职员|店主|保安|门卫|警察|军人|工人|农民|演员|律师|工程师|设计师)$/.test(
            l,
          );
        return (u && i.add(d[1].trim()), u);
      }
      if (t === "scenes" || t === "props") {
        let c = a
          .replace(/[。.]$/, "")
          .split(/[、，,；;]/)
          .map((d) => d.trim());
        return (
          c.length > 0 &&
          c.every(
            (d) =>
              d.length > 0 &&
              d.length <= 40 &&
              !/[。！？：:（）()【】“”「」]/.test(d),
          )
        );
      }
      return !1;
    };
  for (let a of e.split(/\r?\n/)) {
    let c = a.trim();
    if (!c || (!t && /^《[^》\r\n]+》$/.test(c))) continue;
    !t &&
      /^[^：:（）()\r\n]{1,40}[（(][^）)\r\n]{1,80}[）)]\s*[：:]\s*\S/.test(
        c,
      ) &&
      (t = "characters");
    let d =
      /^(人物介绍|角色介绍|角色设定|人物设定|主要人物|人物列表|角色列表|场景介绍|场景设定|场景列表|场景|道具介绍|道具设定|道具列表|道具清单|道具|物品介绍|物品设定|物品列表|物品清单|物品)(?:\s*[：:]\s*(.*))?$/.exec(
        c,
      );
    if (d) {
      if (
        ((t = /^(人物|角色|主要人物)/.test(d[1])
          ? "characters"
          : /^场景/.test(d[1])
            ? "scenes"
            : "props"),
        t === "characters" && (r = !0),
        (s = !1),
        d[2]?.trim())
      ) {
        if (!o(d[2].trim())) return !1;
        ((n = !0), (s = !0));
      }
      continue;
    }
    if ((t !== "characters" && s) || !o(c)) return !1;
    ((n = !0), (s = !0));
  }
  return n;
}
function hi(e) {
  let t =
      /^[\t ]*(?:第[一二三四五六七八九十百零\d]+[幕场](?=[\s：:、.．]|$)|\d+[-－]\d+\s|(?:INT|EXT)\.|【场景[^】]*】)/im.exec(
        e,
      ),
    n = t?.index ?? br(e),
    s = n > 0 && (!t || ma(e.slice(0, n))) ? e.slice(n) : e;
  return fa(s, 650, 231);
}
function Nl(e, t) {
  let n = hi(e).join(""),
    s =
      /^[\t ]*(?:第[一二三四五六七八九十百零\d]+[幕场](?=[\s：:、.．]|$)|\d+[-－]\d+\s|(?:INT|EXT)\.|【场景[^】]*】)/im.exec(
        e,
      ),
    i =
      s &&
      /^(?:人物介绍|角色介绍|角色设定|人物设定|主要人物|人物列表|角色列表)\s*[：:]\s*$/m.test(
        e.slice(0, s.index),
      )
        ? e.slice(0, s.index)
        : n && n !== e && e.endsWith(n)
          ? e.slice(0, e.length - n.length)
          : "";
  if (!i) return [];
  let o = new Map(),
    a = new Set(),
    c = new Map();
  for (let u of i.split(/\r?\n/)) {
    let f =
      /^\s*([^：:（）()\r\n]{1,40})[（(]([^）)\r\n]{1,80})[）)]\s*[：:]/.exec(
        u,
      );
    if (!f || !t.includes(f[1].trim())) continue;
    let m = f[1].trim();
    for (let p of f[2].split(/[\/／、，,；;]/).map((g) => g.trim())) {
      if (/^(?:母亲|父亲|儿子|女儿)$/.test(p)) {
        let g = c.get(p) ?? new Set();
        (g.add(m), c.set(p, g));
      }
      for (let g of t) {
        if (g === m || !p.startsWith(g)) continue;
        let h = p.slice(g.length).replace(/^的/, "");
        if (
          !/^(?:母亲|父亲|妈妈|爸爸|儿子|女儿|妻子|丈夫|哥哥|姐姐|弟弟|妹妹|奶奶|爷爷|外婆|外公|孙女|孙子)$/.test(
            h,
          )
        )
          continue;
        let y = `${g}\0${h}`;
        (o.has(y) && o.get(y).character !== m && a.add(y),
          o.set(y, { actor: g, role: h, character: m }));
      }
    }
  }
  let d = [
      ...new Set([
        ...(c.get("母亲") ?? []),
        ...(c.get("父亲") ?? []),
      ]),
    ],
    l = [
      ...new Set([
        ...(c.get("儿子") ?? []),
        ...(c.get("女儿") ?? []),
      ]),
    ];
  if (d.length === 1 && l.length === 1 && d[0] !== l[0]) {
    let u = d[0],
      f = l[0],
      m = c.get("母亲")?.has(u) ? "母亲" : "父亲",
      p = c.get("儿子")?.has(f) ? "儿子" : "女儿";
    [...o.values()].some(
      (h) =>
        (h.character === u && /母亲|父亲/.test(h.role) && h.actor !== f) ||
        (h.actor === f && h.role === m && h.character !== u) ||
        (h.character === f && /儿子|女儿/.test(h.role) && h.actor !== u),
    ) ||
      (o.set(`${f}\0${m}`, { actor: f, role: m, character: u }),
      o.set(`${u}\0${p}`, { actor: u, role: p, character: f }));
  }
  return [...o].filter(([u]) => !a.has(u)).map(([, u]) => u);
}
function dt(e) {
  return e === "careful" || e === "normal" || e === "brisk" || e === "fluent"
    ? e
    : void 0;
}
export const ORIGINAL_CALIBRATION_SHARED = Object.freeze({si,ct,nn,Mr,Kt,go,Je,La,mn,pn,ca,wr,Er,Nl,Es,Pl,Ki,Dl,$n,uc,_e});
