import assert from "node:assert/strict";
import { test } from "node:test";
import { SkillManager } from "@local/agent-foundation";
import { ContractError, INLINE_SKILL_MAX_BYTES, UNIT_IMAGE_LIMIT, parseUnitRequest } from "../contracts.js";

const base = {
  unitId: "u0123456789abcdef",
  unitToken: "token",
  billingAccount: "user:42",
  purpose: "CHAT",
  route: { adapter: "openai-responses", model: "m", baseUrl: "http://127.0.0.1:1", contextWindow: 32000, maxOutputTokens: 4096 },
  instructions: "",
  text: "hi",
  maxSteps: 4,
};

const skill = (name: string, body = "## 创作策略\n先抛问题") =>
  `---\nname: ${name}\ndescription: "博主「默认系列」系列的创作规则"\nversion: 1.0.0\n---\n\n${body}\n`;

test("未提供 inlineSkills 时为空数组", () => {
  assert.deepEqual(parseUnitRequest(base).inlineSkills, []);
});

test("单元标识在接受任务前使用与持久目录一致的约束校验", () => {
  for (const unitId of ["", "short", "../invalid-unit", "u_invalid unit", "u_invalid\n", "u".repeat(65)]) {
    assert.throws(() => parseUnitRequest({ ...base, unitId }), ContractError);
  }
  assert.equal(parseUnitRequest({ ...base, unitId: "u_valid-123" }).unitId, "u_valid-123");
});

test("图片输入拒绝错误类型和超限数组，不静默丢弃参考图", () => {
  const image = { name: "reference", mimeType: "image/png", base64: "aGVsbG8=" };
  assert.equal(parseUnitRequest({ ...base, images: Array(UNIT_IMAGE_LIMIT).fill(image) }).images.length, UNIT_IMAGE_LIMIT);
  for (const images of [{}, "reference", Array(UNIT_IMAGE_LIMIT + 1).fill(image)]) {
    assert.throws(() => parseUnitRequest({ ...base, images }), ContractError);
  }
});

test("计费账户必须由后端明确提供，且使用用户账户格式", () => {
  assert.equal(parseUnitRequest(base).billingAccount, "user:42");
  for (const billingAccount of [undefined, null, "", "42", "user:", "project:42", "user:42\n"]) {
    assert.throws(() => parseUnitRequest({ ...base, billingAccount }), ContractError);
  }
});

test("内部连接凭据可随单元传入，拒绝换行与超长值", () => {
  assert.equal(parseUnitRequest({ ...base, route: { ...base.route, apiKey: "connection-test-key" } }).route.apiKey, "connection-test-key");
  assert.equal(parseUnitRequest(base).route.apiKey, null);
  for (const apiKey of ["a\r\nb", "x".repeat(4097)]) {
    assert.throws(() => parseUnitRequest({ ...base, route: { ...base.route, apiKey } }), ContractError);
  }
});

test("接受后端生成的规则 Skill", () => {
  const req = parseUnitRequest({ ...base, inlineSkills: [{ name: "creator-12-345678", source: skill("creator-12-345678") }] });
  assert.equal(req.inlineSkills.length, 1);
  assert.equal(req.inlineSkills[0]?.name, "creator-12-345678");
});

test("接受独立视频规则前缀并可由原生 SkillManager 安装", () => {
  const source = skill("reference-1280-123");
  const request = parseUnitRequest({ ...base, inlineSkills: [{ name: "reference-1280-123", source }] });
  const manager = new SkillManager({ put: (_kind: string, value: unknown) => value } as never);
  const installed = manager.install(request.inlineSkills[0]!.source);
  assert.equal(installed.id, "reference-1280-123");
  assert.deepEqual(installed.capabilities, []);
});

test("拒绝非规则前缀或含路径的名称", () => {
  for (const name of ["vimix-reference-recreation", "../creator-1-2", "creator-1/../../x", "Creator-1-2"]) {
    assert.throws(() => parseUnitRequest({ ...base, inlineSkills: [{ name, source: skill(name) }] }), ContractError);
  }
});

test("frontmatter 名称必须与声明名称一致", () => {
  assert.throws(
    () => parseUnitRequest({ ...base, inlineSkills: [{ name: "creator-1-2", source: skill("creator-9-9") }] }),
    ContractError,
  );
});

test("后端生成格式（引号描述，昵称含冒号与引号）可被 SDK SkillManager 安装", () => {
  const source = `---\nname: creator-7-123\ndescription: "Ann: \\"测\\" #1「默认系列」系列的创作规则"\nversion: 1.0.0\n---\n\n## 创作策略\n先抛问题\n`;
  const req = parseUnitRequest({ ...base, inlineSkills: [{ name: "creator-7-123", source }] });
  const manager = new SkillManager({ put: (_kind: string, value: unknown) => value } as never);
  const installed = manager.install(req.inlineSkills[0]!.source);
  assert.equal(installed.id, "creator-7-123");
  assert.equal(installed.description, "Ann: \"测\" #1「默认系列」系列的创作规则");
  assert.deepEqual(installed.capabilities, []);
});

test("超出大小上限或数量上限时拒绝", () => {
  const big = skill("creator-1-2", "字".repeat(INLINE_SKILL_MAX_BYTES / 3 + 10));
  assert.throws(() => parseUnitRequest({ ...base, inlineSkills: [{ name: "creator-1-2", source: big }] }), ContractError);
  const many = ["creator-1-1", "creator-1-2", "creator-1-3"].map((name) => ({ name, source: skill(name) }));
  assert.throws(() => parseUnitRequest({ ...base, inlineSkills: many }), ContractError);
});


test("创作工坊 STUDIO 使用独立用途并仍受原模型与预算宿主契约校验", () => {
  const req = parseUnitRequest({ ...base, purpose: "STUDIO", tools: [], text: "{\"operation\":\"ASSETS\"}" });
  assert.equal(req.purpose, "STUDIO");
  assert.deepEqual(req.tools, []);
  assert.throws(() => parseUnitRequest({ ...base, purpose: "STUDIO", route: { ...base.route, maxOutputTokens: 0 } }), ContractError);
});

test("工坊输出契约只接受有界本地对象Schema并隔离调用方后续修改", () => {
  const outputSchema = { type: "object", properties: { shots: { type: "array", items: { type: "object" } } }, required: ["shots"] };
  const request = parseUnitRequest({ ...base, purpose: "STUDIO", outputSchema });
  assert.deepEqual(request.outputSchema, outputSchema);
  assert.equal(parseUnitRequest(base).outputSchema, undefined);
  outputSchema.required.push("later");
  assert.deepEqual(request.outputSchema?.required, ["shots"]);
  for (const invalid of [true, [], { type: "array" }, { type: "object", $async: true },
    { type: "object", properties: { value: { $ref: "https://example.invalid/schema" } } },
    { type: "object", description: "x".repeat(65_536) }]) {
    assert.throws(() => parseUnitRequest({ ...base, purpose: "STUDIO", outputSchema: invalid }), ContractError);
  }
  assert.throws(() => parseUnitRequest({ ...base, outputSchema: { type: "object" } }), ContractError);
  let nested: Record<string, unknown> = { type: "object" };
  for (let depth = 0; depth < 34; depth++) nested = { type: "object", properties: { child: nested } };
  assert.throws(() => parseUnitRequest({ ...base, purpose: "STUDIO", outputSchema: nested }), ContractError);
});
