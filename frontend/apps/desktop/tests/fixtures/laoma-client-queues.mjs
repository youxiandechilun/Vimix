// Extracted unchanged from supplied laoma 0.1.219 shipped renderer.
// main SHA256 188a9d2d3ac0ee2367e20b63e51b84c6c6d4a07d0c558c315b41e29bd8a510a0; shared SHA256 403be6d6ad5f49f4eedcd1fc3339beefb64476fe4284dcb0da75eb7f1b6925e0.

function eA(e, t, n) {
  let r = e.get(t);
  if (r) return r;
  let a = Promise.resolve().then(n);
  return (
    e.set(t, a),
    a
      .finally(() => {
        e.get(t) === a && e.delete(t);
      })
      .catch(() => {}),
    a
  );
}

async function Gp(e, t) {
  let n = Math.max(1, Math.min(100, Math.trunc(t.maximum ?? 6) || 6)),
    r = Math.max(1, Math.min(n, Math.trunc(t.concurrency) || 1)),
    a = 0,
    s = !1;
  async function i() {
    for (; !s && !t.isStopped() && a < e.length; ) {
      let l = e[a++];
      try {
        await t.run(l);
      } catch (u) {
        throw ((s = !0), u);
      }
    }
  }
  let c = (
    await Promise.allSettled(
      Array.from({ length: Math.min(r, e.length) }, () => i()),
    )
  ).find((l) => l.status === "rejected");
  if (c) throw c.reason;
}

async function SC(e) {
  let t = e.sleep ?? ((n) => new Promise((r) => setTimeout(r, n)));
  for (; !e.isStopped(); ) {
    let n = await e.send(),
      r = await n.json().catch(() => ({}));
    if (
      n.status !== 429 ||
      !["video_user_capacity", "video_global_capacity"].includes(r.code ?? "")
    )
      return { response: n, payload: r };
    e.onWaiting?.(
      r.code === "video_user_capacity"
        ? "50条生成额度已满，排队等待…"
        : "生成队列繁忙，排队等待…",
    );
    let a = Number(n.headers?.get("retry-after")),
      s =
        Number.isFinite(a) && a > 0 ? Math.min(60, Math.max(1, a)) * 1e3 : 1e4;
    for (; s > 0 && !e.isStopped(); ) {
      let i = Math.min(s, 500);
      (await t(i), (s -= i));
    }
  }
  return null;
}

function po(e, t) {
  let n = t.operations.get(e);
  if (n) return n;
  let s = Promise.resolve().then(async () => {
    let r = t.getItems().find((o) => o.id === e);
    if (!r)
      throw new Error(
        "角色已删除，未提交生成",
      );
    let i;
    if (r.identityId) {
      if (
        ((i = t.getItems().find((c) => c.id === r.identityId)),
        !i || i.identityId || i.id === r.id)
      )
        throw new Error(
          "主角色关联无效，请重新提取或修正造型关联",
        );
      let o = t.operations.get(i.id);
      if (o || !i.imageUrl) {
        t.onWaiting?.(e, i.name);
        let c = await (o ?? po(i.id, t));
        i = { ...i, imageUrl: c };
      }
      if (!i.imageUrl)
        throw new Error(
          "主角色图片尚未完成，未提交换装生成",
        );
      let a = t.getItems().find((c) => c.id === e);
      if (!a || a.identityId !== i.id)
        throw new Error(
          "造型关联已修改，未使用过期主角色生成",
        );
      return t.generate(a, i);
    }
    return t.generate(r);
  });
  return (
    t.operations.set(e, s),
    s
      .finally(() => {
        t.operations.get(e) === s && t.operations.delete(e);
      })
      .catch(() => {}),
    s
  );
}

export { eA, Gp, SC, po };
