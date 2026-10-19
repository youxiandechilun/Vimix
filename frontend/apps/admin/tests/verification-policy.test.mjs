import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const server = await createServer({ root: resolve(import.meta.dirname, ".."), server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { policyDraft, policyFieldError, policyFromDraft, policyDuration } = await server.ssrLoadModule("/src/modules/access/verification-policy.ts");
const standard = { codeLength: 6, ttlSeconds: 300, resendSeconds: 60, maxAttempts: 5 };

test("验证码有效期按分钟编辑，非整分钟原样保留", () => {
  assert.deepEqual(policyDraft(standard), { codeLength: 6, ttlMinutes: 5, ttlExtraSeconds: 0, resendSeconds: 60, maxAttempts: 5 });
  for (const seconds of [60, 61, 90, 299, 300, 2_147_483_647]) {
    const policy = { ...standard, ttlSeconds: seconds };
    assert.deepEqual(policyFromDraft(policyDraft(policy)), policy);
  }
  assert.equal(policyDuration(300), "5 分钟");
  assert.equal(policyDuration(61), "1 分钟 1 秒");
});

test("验证码规则拒绝小数、空值和超范围数，不自动舍入", () => {
  const draft = policyDraft(standard);
  for (const invalid of [
    { ttlMinutes: 1.5 }, { ttlMinutes: undefined }, { ttlMinutes: 0 },
    { ttlExtraSeconds: 0.5 }, { ttlExtraSeconds: 60 }, { ttlExtraSeconds: undefined },
    { resendSeconds: 9 }, { resendSeconds: 60.5 }, { resendSeconds: Infinity }, { resendSeconds: 2_147_483_648 },
    { maxAttempts: 1.5 }, { maxAttempts: 11 }, { maxAttempts: undefined }, { codeLength: 9 },
    { ttlMinutes: 35_791_394, ttlExtraSeconds: 8 },
  ]) assert.throws(() => policyFromDraft({ ...draft, ...invalid }));
  assert.equal(policyFieldError("maxAttempts", { ...draft, maxAttempts: 1.5 }), "请填写 1 至 10 的整数次数");
  assert.equal(policyFromDraft({ ...draft, ttlMinutes: 1, ttlExtraSeconds: 30 }).ttlSeconds, 90);
});
