/** Exact pure shared asset parser/merge dependencies from laoma 0.1.219.
 * Original shared SHA256 403be6d6ad5f49f4eedcd1fc3339beefb64476fe4284dcb0da75eb7f1b6925e0; declarations/offsets are in the extraction manifest.
 * No application imports, bootstrap, UI, storage, transport or API credentials.
 */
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
function fo(e) {
  if (/^\d{1,3}$/.test(e)) return Number(e);
  let t = "零一二三四五六七八九";
  if (e === "两") return 2;
  if (e.length === 1) return t.includes(e) ? t.indexOf(e) : null;
  if (/^[一二三四五六七八九]?十[一二三四五六七八九]?$/.test(e)) {
    let [n, s] = e.split("十");
    return (n ? t.indexOf(n) : 1) * 10 + (s ? t.indexOf(s) : 0);
  }
  return null;
}
function Ds(e) {
  let t = e.match(/([0-9零一二三四五六七八九十两]{1,3})(?:周)?岁/);
  if (t) {
    let n = fo(t[1]);
    if (n !== null && n <= 120) return { min: n, max: n };
  }
  for (let [n, s, r] of [
    [/婴儿|婴幼|幼儿/, 0, 5],
    [/童年|儿童|孩童|小孩|男孩|女孩|小男生|小女生/, 0, 12],
    [/少年|少女|青少年/, 13, 17],
    [/青年|年轻/, 18, 39],
    [/中年/, 40, 59],
    [/老年|晚年|年迈|老人/, 60, 120],
    [/成年/, 18, 120],
  ])
    if (n.test(e)) return { min: s, max: r };
}
function vs(e) {
  return (
    Ds(
      `${e.lookStage ?? ""} ${e.identityId ? e.name.split(/[-—]/).slice(1).join("-") : ""}`,
    ) ?? Ds(e.description.split(/[。\n]/, 1)[0])
  );
}
function Ht(e, t) {
  if (
    e.id === t.id ||
    !e.lookEvidence ||
    !/岁|童年|儿童|幼年|少年|少女|青年|年轻|中年|老年|晚年|成年|多年[前后]|[一二三四五六七八九十百\d]+年[前后]|长大|年幼/.test(
      e.lookEvidence,
    )
  )
    return "same";
  let n = vs(e),
    s = vs(t);
  if (n && s) {
    if (n.max < s.min || s.max < n.min) return "different";
    if (n.min === s.min && n.max === s.max) return "same";
    if (n.min === n.max && s.min === s.max)
      return n.min === s.min ? "same" : "different";
    if (Math.max(n.max - n.min, s.max - s.min) < 60) return "same";
  }
  let r = e.lookStage ?? "";
  return (n && !s) ||
    /童年|儿童|幼年|少年|少女|青年|年轻|中年|老年|晚年|成年|\d+岁|[一二三四五六七八九十两]+岁|多年[前后]|[一二三四五六七八九十百\d]+年[前后]|回忆|闪回|年龄/.test(
      r,
    )
    ? "unknown"
    : (/换装|换上|常服|工作服|礼服|便服|服装|穿着|穿上|伪装|妆发/.test(r),
      "same");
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
function gr(e, t = !1) {
  return Array.isArray(e)
    ? e.slice(0, 100).flatMap((n) => {
        if (!n || typeof n != "object") return [];
        let s = n,
          r = typeof s.name == "string" ? s.name.trim().slice(0, 80) : "",
          i =
            typeof s.description == "string" ? s.description.slice(0, 2e3) : "",
          o = {};
        if (t && s.voiceDescription !== void 0) {
          if (
            typeof s.voiceDescription != "string" ||
            s.voiceDescription.length > 300
          )
            throw Error(
              "人物声线格式无效或超过300字，未应用提取结果",
            );
          o.voiceDescription = s.voiceDescription;
        }
        for (let [a, c] of [
          ["identityName", 80],
          ["lookStage", 300],
          ["lookEvidence", 2e3],
        ])
          if (s[a] !== void 0) {
            if (typeof s[a] != "string" || s[a].length > c)
              throw Error(
                "人物造型身份或原文依据格式无效，未应用提取结果",
              );
            o[a] = s[a].trim();
          }
        return r ? [{ name: r, description: i, ...o }] : [];
      })
    : [];
}
function dc(e) {
  let t = ct(e),
    n = gr(t.characters, !0),
    s = gr(t.scenes),
    r = gr(t.props);
  if (!n.length && !s.length && !r.length)
    throw new Error(
      "模型没有提取出角色、场景或物品，请检查剧本",
    );
  return { characters: n, scenes: s, props: r };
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
function xr(e) {
  return (
    !/[“”「」『』"]/u.test(e) &&
    /(?:^|[，,。；;])\s*(?:产品特写|物品特写|场景特写|画面特写|视觉画面|画面内容)\s*$/u.test(
      e,
    )
  );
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
function Oc(e, t = []) {
  let { groups: n, quotes: s } = Yt(e),
    r = Rr(e, t),
    i = r
      .filter((d) => d.profile)
      .flatMap((d) =>
        (/^\s*([^：:（）()\r\n]+)(?=[（(:：])/u.exec(d.text)?.[1] ?? "")
          .split(/[、，,]/u)
          .map((u) => u.trim().replace(/等$/u, ""))
          .filter((u) => /^[\p{L}·]{1,12}$/u.test(u)),
      ),
    o = [...new Set([...t, ...i])],
    a = r
      .filter((d) => !d.profile && !ze(d.text))
      .flatMap((d) => {
        let l = xt(e, d, [...n, ...s]);
        if (l < 0) return [];
        let u = e.slice(d.start, l).trim();
        return st(u, o) !== null ? [] : /^[\p{L}·]{1,6}$/u.test(u) ? [u] : [];
      }),
    c = [...new Set([...o, ...a])];
  return $r(e, c, n, s, r)
    .filter((d) => d.speaker && d.text.trim())
    .map((d) => {
      let l = n.filter((y) => y.start >= d.headStart && y.end <= d.colon),
        u = d.colon + 1;
      for (; u < d.bodyEnd; ) {
        if (/\s/u.test(e[u])) {
          u++;
          continue;
        }
        let y = n.find((S) => S.start === u && S.end <= d.bodyEnd);
        if (!y) break;
        (l.push(y), (u = y.end));
      }
      let m =
          (d.head.startsWith(d.speaker) && !/[（(]/u.test(d.head)
            ? d.head.slice(d.speaker.length).trim()
            : "") + l.map((y) => e.slice(y.start, y.end)).join(""),
        p = Math.max(d.colon, ...l.map((y) => y.end)),
        g =
          /电话(?:另一端|另一头|那头|里|中)|那头传来|画外音|旁白|仅(?:有)?声音|只闻其声|未出镜|不出镜|回复?语音|发来(?:的)?语音/u.test(
            m,
          ),
        h =
          !g &&
          /站在|坐在|蹲在|走[向到出进]|拿[起出着]|手[里中]拿|递[给到]|捞|扶[着起]|推门|进[屋门]|拉[着住起]|掏出|拎[着起]|攥着/u.test(
            m,
          );
      return {
        name: d.speaker,
        stage: m,
        sourceStart: d.headStart,
        sourceEnd: p,
        quote: e.slice(d.headStart, p),
        remoteHint: g,
        visualAction: h,
      };
    });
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
var Cr = ["characters", "scenes", "props"];
var _r = {
    characters: "角色",
    scenes: "场景",
    props: "物品",
  };
function Fu(e, t, n = () => crypto.randomUUID()) {
  if (
    t.characters.some(
      (o) =>
        o.voiceDescription !== void 0 &&
        (typeof o.voiceDescription != "string" ||
          o.voiceDescription.length > 300),
    )
  )
    return {
      project: e,
      error:
        "人物声线格式无效或超过300字，未应用本次提取",
    };
  let s = {};
  for (let o of Cr) {
    let a = new Set(e[o].map((d) => d.name.trim().toLocaleLowerCase()));
    s[o] = t[o].filter((d) => {
      let l = d.name.trim().toLocaleLowerCase();
      return !l || a.has(l) ? !1 : (a.add(l), !0);
    });
    let c = e[o].length + s[o].length;
    if (c > 100)
      return {
        project: e,
        error: `${_r[o]}提取后将有 ${c} 个，超过 100 个上限。本次提取结果未应用，原素材已保留，请先精简后重试。`,
      };
  }
  for (let o of s.characters) {
    if (!o.identityName) {
      if (o.lookStage || o.lookEvidence)
        return {
          project: e,
          error: `“${o.name}”缺少主角色关联，未应用本次提取`,
        };
      continue;
    }
    if (
      [
        ...e.characters.filter((c) => !c.identityId),
        ...s.characters.filter((c) => !c.identityName),
      ].filter((c) => c.name === o.identityName).length !== 1 ||
      o.identityName === o.name ||
      !o.lookStage?.trim() ||
      !o.lookEvidence?.trim() ||
      !e.scriptText.includes(o.lookEvidence)
    )
      return {
        project: e,
        error: `“${o.name}”的主角色、换装阶段或原文依据无效，未应用本次提取`,
      };
  }
  let r = { ...e };
  for (let o of Cr)
    r[o] = [
      ...e[o],
      ...s[o].map((a) => ({
        id: n(),
        name: a.name.trim(),
        description: a.description,
        imageUrl: "",
        referenceImages: [],
        layoutStyle: oi(_r[o]),
        imagePrompt: "",
        ...(o === "characters" && a.voiceDescription !== void 0
          ? { voiceDescription: a.voiceDescription }
          : {}),
      })),
    ];
  for (let o of s.characters.filter((a) => a.identityName)) {
    let a = r.characters.find((d) => d.name === o.name),
      c = r.characters.find((d) => d.name === o.identityName && !d.identityId);
    ((a.identityId = c.id),
      (a.lookStage = o.lookStage),
      (a.lookEvidence = o.lookEvidence));
  }
  r.characters = r.characters.map((o) => {
    if (o.identityLocked || o.voiceDescription?.trim()) return o;
    let a = t.characters.filter(
        (d) =>
          d.name.trim().toLocaleLowerCase() ===
          o.name.trim().toLocaleLowerCase(),
      ),
      c = a.length === 1 ? a[0].voiceDescription : void 0;
    return c?.trim() ? { ...o, voiceDescription: c } : o;
  });
  let i = new Set(s.characters.map((o) => o.name.trim()));
  return (
    (r.characters = r.characters.map((o) => {
      if (
        !o.identityId ||
        (!i.has(o.name) &&
          e.characters.find((c) => c.id === o.id)?.voiceDescription?.trim()) ||
        o.identityLocked
      )
        return o;
      let a = r.characters.find((c) => c.id === o.identityId);
      return a?.voiceDescription?.trim() && Ht(o, a) === "same"
        ? { ...o, voiceDescription: a.voiceDescription }
        : o;
    })),
    (r.storyboards = (e.storyboards ?? []).map((o) => {
      if (!o.structuredPrompt) return o;
      let a = si(e, [o]);
      if (a.staleLinks.length || a.bindingConflicts.length) return o;
      let c = a.missingAssets.flatMap((d) => {
        let l = r[d.kind].filter((f) => f.name === d.assetName);
        if (l.length !== 1) return [];
        let u = l[0].id;
        return (o.excludedAssetIds ?? []).includes(u) ||
          (o.linkedAssetIds ?? []).includes(u)
          ? []
          : [u];
      });
      return c.length
        ? {
            ...o,
            automaticAssetIds: [
              ...new Set([...(o.automaticAssetIds ?? Mr(e, o)), ...c]),
            ],
          }
        : o;
    })),
    { project: r }
  );
}
var Ur = [
    {
      id: "modern-realistic",
      name: "真人现代短剧",
      summary: "自然肤质 \xB7 电影光线",
      color: "#95633a",
      look: "真人实拍质感，自然肤质、真实衣料与空间比例，克制电影调色",
      camera:
        "稳定双人中景与中近景正反打，细微表演，缓推突出情绪",
      avoid:
        "卡通脸、塑料皮肤、过度磨皮",
    },
    {
      id: "anime-3d",
      name: "国风3D动漫",
      summary: "三维角色 \xB7 东方美术",
      color: "#56776c",
      look: "国风三维动画，风格化3D角色，精细织物与分层材质，柔和体积光",
      camera:
        "有空间层次的三维构图，流畅跟拍与克制环绕，动作保持重量感",
      avoid:
        "真人摄影皮肤、二维平涂、廉价游戏贴图",
    },
    {
      id: "fantasy-2-5d",
      name: "日韩2.5D唯美幻想",
      summary: "柔光 \xB7 唯美CG",
      color: "#9675b5",
      look: "日韩2.5D唯美CG，精细角色轮廓，柔和渐变着色，通透色彩与轻盈景深",
      camera:
        "柔缓推拉，分层前后景，眼神与光线变化承接情绪",
      avoid:
        "粗黑硬线、纪实噪点、写实粗粝皮肤",
    },
    {
      id: "republic-film",
      name: "民国电影质感",
      summary: "暖褐色 \xB7 胶片层次",
      color: "#94764c",
      look: "民国电影的暖褐胶片色调、窗光明暗层次、细腻布料纹理；服饰时代仍以原剧本为准",
      camera:
        "端正构图与门窗框景，沉稳移动，利用前景遮挡表现人物关系",
      avoid:
        "擅改剧本年代、霓虹科幻背景、卡通渲染",
    },
    {
      id: "period-realistic",
      name: "古风真人短剧",
      summary: "古典构图 \xB7 写实材质",
      color: "#9e5860",
      look: "真人古典影像审美，柔和侧光、织物质感、留白与雅致配色；不擅自改变原作服饰时代",
      camera:
        "框景和对称构图，稳镜与缓推，手部和目光细节，空间调度清晰",
      avoid:
        "游戏CG脸、夸张特效、替换原作时代",
    },
    {
      id: "xianxia",
      name: "玄幻修仙风格",
      summary: "东方幻想 \xB7 立体CG",
      color: "#537981",
      look: "东方玄幻三维CG审美，层叠空间、清透空气感、细腻衣料及冷暖光；仅呈现原剧本已有奇幻元素",
      camera:
        "舒展构图，清晰动作路径，景深与机位变化表现空间尺度",
      avoid:
        "凭空添加法术或飞行、无依据粒子、廉价游戏截图",
    },
    {
      id: "kids-animation",
      name: "儿童动画风格",
      summary: "圆润造型 \xB7 明快色彩",
      color: "#dc9b43",
      look: "童趣三维动画，圆润几何造型，明快协调色彩，柔软材质与柔和照明",
      camera:
        "易读的中景和完整动作，友好机位高度，表情清晰但不过度变形",
      avoid:
        "写实惊悚皮肤、强烈闪烁、脏灰画面",
    },
    {
      id: "romance-anime",
      name: "言情动漫风格",
      summary: "细腻线条 \xB7 柔和色调",
      color: "#c17c8b",
      look: "言情二维动漫，干净细腻线稿、柔和赛璐璐着色、精致服装线条与柔光",
      camera:
        "眼神特写、双人关系构图、轻缓推近与留白，反应镜头服务原剧情",
      avoid:
        "真人毛孔、夸张肌肉、美式粗线条",
    },
    {
      id: "japanese-anime",
      name: "日系赛璐璐风",
      summary: "二维手绘 \xB7 清晰色块",
      color: "#497cae",
      look: "日系二维手绘赛璐璐，清晰轮廓、分明色块、手绘背景、统一线条粗细",
      camera:
        "明确景别切换、层次构图，关键动作与停顿协调，不靠高速碎剪推进",
      avoid:
        "真人摄影、三维塑料材质、全程柔焦",
    },
    {
      id: "chinese-mystery",
      name: "新中式怪谈",
      summary: "低照度 \xB7 中式悬疑",
      color: "#3f6669",
      look: "新中式悬疑影像，低饱和青灰、克制暗部、局部实景光源和潮湿空气感",
      camera:
        "负空间、局部遮挡、缓慢推进、视线与听者反应制造张力",
      avoid:
        "无依据鬼怪、擅加惊吓剧情、亮丽卡通色",
    },
    {
      id: "daily-vlog",
      name: "现代日常Vlog",
      summary: "生活自然光 \xB7 轻手持",
      color: "#92a07a",
      look: "生活纪实影像，自然可用光、真实肤色、日常空间与不过度修饰的材质",
      camera:
        "轻微手持呼吸感、眼平机位、自然跟随人物动作，避免无依据戏剧打光",
      avoid:
        "大片式过强轮廓光、过度磨皮、动漫比例",
    },
    {
      id: "crime-film",
      name: "现代悬疑电影",
      summary: "冷调 \xB7 现实张力",
      color: "#566c83",
      look: "现实悬疑电影，克制冷调、真实材质、有动机的明暗对比、细腻暗部层次",
      camera:
        "过肩与局部特写，稳定轴线，视线和道具信息组织悬念",
      avoid:
        "擅加犯罪或暴力事件、鲜艳童趣配色、游戏UI",
    },
    {
      id: "western-city",
      name: "欧美都市风格",
      summary: "都市光影 \xB7 电影层次",
      color: "#986f51",
      look: "欧美都市电影视觉，成熟冷暖对比、真实建筑空间、细腻胶片纹理；角色身份与地域不变",
      camera:
        "都市空间层次构图，利落正反打与动机明确的跟拍，克制自然表演",
      avoid:
        "擅改人物族裔与城市、广告式假笑、卡通材质",
    },
    {
      id: "chibi",
      name: "Q版萌系风格",
      summary: "二至三头身 \xB7 软萌色彩",
      color: "#b794a3",
      look: "Q版萌系二至三头身角色，圆润简化轮廓、柔软色彩，服饰道具保持原作识别特征",
      camera:
        "眼平中景、清晰肢体表达、小幅动作与可读反应，避免肢体遮挡",
      avoid:
        "写实成人比例、真人毛孔、肢体穿模",
    },
    {
      id: "american-comic",
      name: "硬核美漫风",
      summary: "粗线条 \xB7 高对比色块",
      color: "#b17540",
      look: "美式漫画视觉，硬朗轮廓、粗线条、高对比色块、克制网点纹理，不出现文字气泡",
      camera:
        "有力斜线构图与明确动作轴线，低机位和近景强调原剧本已有动作",
      avoid:
        "新增打斗、对白气泡、日系柔光、真人摄影",
    },
    {
      id: "custom",
      name: "自定义风格",
      summary: "填写自己的视觉要求",
      color: "#627b8e",
      look: "严格遵循用户填写的视觉材质、色彩与表现媒介，全片保持统一",
      camera:
        "按自定义视觉要求设计构图与运镜，保持空间连续和自然对白节奏",
      avoid:
        "无依据混搭、改变剧本事实",
    },
  ];
function oi(e) {
  return e === "角色"
    ? "三视图"
    : e === "场景"
      ? "场景四视图横版"
      : e === "物品"
        ? "多宫格"
        : "无";
}
function pl(e, t) {
  if (
    Fr(t).id !== "modern-realistic" ||
    !e ||
    typeof e != "object" ||
    Array.isArray(e)
  )
    return [];
  let n = e,
    s = [],
    r = (i) => (Array.isArray(n[i]) ? n[i] : []);
  for (let i of r("characters")) {
    let o =
        typeof i.name == "string" && i.name.trim()
          ? i.name.trim()
          : "未命名人物",
      a = typeof i.description == "string" ? i.description.trim() : "";
    (a.length < 60 ||
      !/[脸面眉眼鼻唇五官]/.test(a) ||
      !/[发髮头巾头饰帽]/.test(a) ||
      !/[衣服衫裙裤袍鞋装]/.test(a)) &&
      s.push(
        `人物“${o}”描述过短或缺少外形、五官、发型、服装等细节`,
      );
  }
  for (let i of r("scenes")) {
    let o =
        typeof i.name == "string" && i.name.trim()
          ? i.name.trim()
          : "未命名场景",
      a = typeof i.description == "string" ? i.description.trim() : "";
    (!a.startsWith(
      "视觉画面：(空镜头), (无人物)",
    ) ||
      !a.includes("画面中空无一人")) &&
      s.push(
        `场景“${o}”必须使用空镜头、无人物的现代短剧格式`,
      );
  }
  for (let i of r("props")) {
    let o =
        typeof i.name == "string" && i.name.trim()
          ? i.name.trim()
          : "未命名道具",
      a = typeof i.description == "string" ? i.description.trim() : "";
    (a.length < 30 || !a.includes("白色背景")) &&
      s.push(
        `道具“${o}”描述过短或缺少白色背景`,
      );
  }
  return s;
}
var ia = {
  "modern-realistic": [
    "古装",
    "宫殿",
    "王府",
    "客栈",
    "马匹",
    "马车",
    "盔甲",
    "朝服",
    "宫女",
    "大侠",
  ],
  "daily-vlog": [
    "古装",
    "宫殿",
    "王府",
    "马匹",
    "马车",
    "盔甲",
    "朝服",
  ],
  "period-realistic": [
    "手机",
    "汽车",
    "西装",
    "电脑",
    "地铁",
    "现代办公",
  ],
};
function gl(e, t) {
  let n = Fr(t),
    s = ia[n.id] ?? [],
    r = (o) => {
      if (typeof o == "string") return o;
      if (Array.isArray(o)) return o.map(r).join(" ");
      if (!o || typeof o != "object") return "";
      let a = o,
        c = [
          "description",
          "visual",
          "camera",
          "action",
          "sceneState",
          "performance",
          "continuity",
          "visualStyle",
          "look",
        ]
          .map((l) => a[l])
          .filter((l) => typeof l == "string")
          .join(" "),
        d = [
          "characters",
          "scenes",
          "props",
          "shots",
          "timeline",
          "structuredPrompt",
        ]
          .map((l) => r(a[l]))
          .filter(Boolean)
          .join(" ");
      return `${c} ${d}`.trim();
    },
    i = r(e);
  return s.filter((o) => i.includes(o));
}
function Go(e) {
  if (!e || typeof e != "object" || Array.isArray(e)) return null;
  let t = e;
  return Object.keys(t).some((n) => n !== "presetId" && n !== "customPrompt") ||
    !Ur.some((n) => n.id === t.presetId) ||
    (t.customPrompt !== void 0 &&
      (typeof t.customPrompt != "string" || t.customPrompt.length > 1e3))
    ? null
    : { presetId: t.presetId, customPrompt: t.customPrompt?.trim() ?? "" };
}
function Fr(e) {
  return Ur.find((t) => t.id === e?.presetId) ?? Ur[0];
}
export const ORIGINAL_ASSET_SHARED = Object.freeze({Ur,br,Oc,dc,Fu,Go,pl,gl});
