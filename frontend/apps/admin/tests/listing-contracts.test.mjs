import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const root = resolve(import.meta.dirname, "..");
const server = await createServer({ root, server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(async () => { await server.close(); });
const { micro, parseVoid } = await server.ssrLoadModule("/src/http/parse.ts");
const { parseUserPage, parseCreditStats, parsePendingList } = await server.ssrLoadModule("/src/pages/listing/contracts.ts");

test("积分支持完整整数串，拒绝已丢精度的数字和小数", () => {
  assert.equal(micro("900719925474099312345"), "900719925474099312345");
  assert.equal(micro(-100), "-100");
  for (const value of [9007199254740992, 0.5, "1.5", "not-a-number", null]) {
    assert.throws(() => micro(value), { code: "BAD_RESPONSE" });
  }
});
test("用户分页边界验证空值、集合和字段类型", () => {
  const user = { id: 1, accountName: "demo", nickname: "测试", email: null, phone: null, status: "ACTIVE", isDev: true, createdAt: "2026-10-19T00:00:00Z" };
  const page = { list: [user], total: 1, page: 1, pageSize: 20 };
  assert.deepEqual(parseUserPage(page).list[0], user);
  for (const invalid of [{ ...page, list: null }, { ...page, total: "1" }, { ...page, list: [{ ...user, isDev: 1 }] }, { ...page, list: [{ id: 1 }] }]) {
    assert.throws(() => parseUserPage(invalid), { code: "BAD_RESPONSE" });
  }
});
test("账本合计可以为负，空对账列表有效，Void仅接受null", () => {
  assert.equal(parseCreditStats([{ entryType: "DEBIT", amountMicro: -100, count: 1 }])[0].amountMicro, "-100");
  assert.deepEqual(parsePendingList([]), []);
  assert.equal(parseVoid(null), undefined);
  assert.throws(() => parseVoid({}), { code: "BAD_RESPONSE" });
});
