import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";
import { effectScope, nextTick, reactive } from "vue";

const server = await createServer({ root: resolve(import.meta.dirname, ".."), server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { paginationState, parsePageJump } = await server.ssrLoadModule("/src/components/pagination-state.ts");
const { usePaginationCorrection } = await server.ssrLoadModule("/src/components/use-pagination-correction.ts");

test("分页按原页大小计算，空结果和首尾边界有明确禁用状态", () => {
  assert.deepEqual(paginationState(0, 20, 1), { totalPages: 0, currentPage: 1, hasPrevious: false, hasNext: false });
  assert.deepEqual(paginationState(41, 20, 1), { totalPages: 3, currentPage: 1, hasPrevious: false, hasNext: true });
  assert.deepEqual(paginationState(41, 20, 3), { totalPages: 3, currentPage: 3, hasPrevious: true, hasNext: false });
  assert.equal(paginationState(61, 30, 2).totalPages, 3);
  assert.equal(paginationState(11, 10, 1).totalPages, 2);
  assert.equal(paginationState(5, 20, 9).currentPage, 1);
  for (const [total, size] of [[-1, 20], [1, 0], [Infinity, 20], [1.5, 20]]) assert.equal(paginationState(total, size, 1).totalPages, 0);
});

test("跳转只接受范围内的正整数，不截断小数或指数写法", () => {
  assert.deepEqual(parsePageJump("1", 10), { valid: true, page: 1 });
  assert.deepEqual(parsePageJump(" 10 ", 10), { valid: true, page: 10 });
  for (const input of ["", "0", "-1", "01", "+2", "1.5", "1e2", "1x", "11", "9007199254740993"]) {
    assert.equal(parsePageJump(input, 10).valid, false, input);
  }
  assert.equal(parsePageJump("1", 0).valid, false);
});

test("总数缩减时等待加载结束，再同步父页码并只重查一次", async () => {
  const input = reactive({ total: 60, pageSize: 20, currentPage: 3, disabled: true });
  const corrections = [];
  const scope = effectScope();
  scope.run(() => usePaginationCorrection(() => input, (page) => {
    corrections.push(page);
    input.currentPage = page;
    input.disabled = true;
  }));
  input.total = 20;
  await nextTick();
  assert.deepEqual(corrections, []);
  assert.equal(input.currentPage, 3);
  input.disabled = false;
  await nextTick();
  assert.deepEqual(corrections, [1]);
  assert.equal(input.currentPage, 1);
  input.disabled = false;
  await nextTick();
  assert.deepEqual(corrections, [1]);
  scope.stop();
});

test("初始和加载中的零总数不会提前回第一页，空结果加载结束后会纠正", async () => {
  const input = reactive({ total: 0, pageSize: 20, currentPage: 3, disabled: false });
  const corrections = [];
  const scope = effectScope();
  scope.run(() => usePaginationCorrection(() => input, (page) => { corrections.push(page); input.currentPage = page; }));
  await nextTick();
  assert.deepEqual(corrections, []);
  input.disabled = true;
  await nextTick();
  assert.deepEqual(corrections, []);
  input.total = 60;
  input.disabled = false;
  await nextTick();
  assert.equal(input.currentPage, 3);
  assert.deepEqual(corrections, []);
  input.disabled = true;
  input.total = 0;
  await nextTick();
  assert.equal(input.currentPage, 3);
  input.disabled = false;
  await nextTick();
  assert.equal(input.currentPage, 1);
  assert.deepEqual(corrections, [1]);
  scope.stop();
});

test("父状态尚未接收纠正时重复加载通知不会重复发出同一纠正", async () => {
  const input = reactive({ total: 60, pageSize: 20, currentPage: 3, disabled: false });
  const corrections = [];
  const scope = effectScope();
  scope.run(() => usePaginationCorrection(() => input, (page) => { corrections.push(page); }));
  input.total = 20;
  await nextTick();
  input.disabled = true;
  await nextTick();
  input.disabled = false;
  await nextTick();
  assert.deepEqual(corrections, [1]);
  scope.stop();
});
