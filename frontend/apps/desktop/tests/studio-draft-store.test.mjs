import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { componentServer } from './helpers/component-host.mjs';
import { memoryStorage, studioIndexedDB, until } from './helpers/studio-indexeddb.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'));
after(() => server.close());
const { createStudioDraftStore, getStudioDraftStore } = await server.ssrLoadModule('/src/utils/studio-draft-store.ts');
const name = 'vimix.studio.v1:1:12';
const archive = `${name}:unreadable:123:original`;
const setup = (entries = []) => {
  const indexedDB = studioIndexedDB(), localStorage = memoryStorage(entries);
  return { indexedDB, localStorage, store: createStudioDraftStore({ indexedDB, localStorage }) };
};

test('无IndexedDB的Node保留同步localStorage时序及原始字节，不清其他日志', async () => {
  const localStorage = memoryStorage([['vimix.studio.ai.receipt', 'paid-receipt']]);
  const store = createStudioDraftStore({ indexedDB: null, localStorage });
  const raw = '  {坏稿\r\n"emoji":"👩🏻‍🚀"}  ';
  assert.equal(store.write(name, raw), undefined);
  assert.equal(store.read(name), raw);
  assert.equal(store.write(name, 'new', { key: archive, raw }), undefined);
  assert.equal(store.read(archive), raw); assert.equal(store.read(name), 'new');
  await store.flush(name);
  assert.equal(localStorage.getItem('vimix.studio.ai.receipt'), 'paid-receipt');
});

test('同步备份失败不覆盖原稿，替换失败仍留原稿及原字节备份', () => {
  const localStorage = memoryStorage([[name, 'original']]);
  const store = createStudioDraftStore({ indexedDB: null, localStorage });
  const quota = new DOMException('full', 'QuotaExceededError');
  localStorage.setItem = () => { throw quota; };
  assert.throws(() => store.write(name, 'new', { key: archive, raw: 'original' }), cause => cause === quota);
  assert.equal(store.read(name), 'original'); assert.equal(store.read(archive), null);
  localStorage.setItem = (key, raw) => { if (key === name) throw quota; localStorage.data.set(key, raw); };
  assert.throws(() => store.write(name, 'new', { key: archive, raw: 'original' }), cause => cause === quota);
  assert.equal(store.read(name), 'original'); assert.equal(store.read(archive), 'original');
});

test('主存储迁移所有studio草稿和unreadable备份，提交与回读后才删除；receipt不触碰', async () => {
  const backup = `${name}:unreadable:1`, other = 'vimix.studio.v1:2:new';
  const receipt = 'vimix.studio.ai.receipt:paid', media = 'vimix.video.receipt:77';
  const raw = '\r\n  {"big":"' + '镜'.repeat(80_000) + '"}\r\n';
  const { indexedDB, localStorage, store } = setup([[name, raw], [backup, '\u0000坏稿👩🏻‍🚀'],
    [other, 'other-account'], [receipt, 'charged'], [media, 'submitted']]);
  const removed = [];
  localStorage.removeItem = key => {
    assert.equal(indexedDB.data.get(key), localStorage.getItem(key));
    assert.ok(indexedDB.log.filter(row => row[0] === 'get' && row[1] === key).length >= 2);
    removed.push(key); localStorage.data.delete(key);
  };
  assert.equal(await store.read(name), raw);
  assert.deepEqual(removed, [name, backup, other]);
  assert.equal(await store.read(backup), '\u0000坏稿👩🏻‍🚀');
  assert.deepEqual([...localStorage.data], [[receipt, 'charged'], [media, 'submitted']]);
  await store.write(name, 'large new snapshot');
  assert.equal(localStorage.getItem(name), null); assert.equal(indexedDB.data.get(name), 'large new snapshot');
});

test('IDB可用时localStorage写满也不会重新落回localStorage', async () => {
  const { indexedDB, localStorage, store } = setup();
  localStorage.setItem = () => { throw new DOMException('full', 'QuotaExceededError'); };
  await store.write(name, '大文档'.repeat(100_000));
  assert.equal(await store.read(name), '大文档'.repeat(100_000));
  assert.equal(localStorage.length, 0); assert.equal(indexedDB.data.size, 1);
});

test('事务complete前不能报告成功，之后的同key写读及flush严格排队', async () => {
  const { indexedDB, store } = setup();
  indexedDB.holdMode = 'readwrite';
  let firstDone = false, secondDone = false, flushed = false;
  const first = store.write(name, 'first').then(() => { firstDone = true; });
  const second = store.write(name, 'second').then(() => { secondDone = true; });
  const read = store.read(name);
  const flush = store.flush(name).then(() => { flushed = true; });
  await until(() => indexedDB.held);
  assert.equal(firstDone, false); assert.equal(secondDone, false); assert.equal(flushed, false);
  assert.equal(indexedDB.data.has(name), false);
  assert.equal(indexedDB.log.filter(row => row[0] === 'put').length, 1);
  indexedDB.held.commit();
  await Promise.all([first, second, flush]);
  assert.equal(await read, 'second'); assert.equal(indexedDB.data.get(name), 'second');
});

test('不同项目排队互不等待未完成的应用任务，IDB仍自行保证事务顺序', async () => {
  const { store } = setup();
  const other = 'vimix.studio.v1:2:22';
  await Promise.all([store.write(name, 'a'), store.write(other, 'b')]);
  assert.equal(await store.read(name), 'a'); assert.equal(await store.read(other), 'b');
});

test('archive与replace同事务，成功请求后的abort仍回滚两者并让flush报错', async () => {
  const { indexedDB, store } = setup();
  await store.write(name, ' \r\noriginal👩🏻‍🚀 ');
  indexedDB.abortMode = 'readwrite';
  await assert.rejects(store.write(name, 'replacement', { key: archive, raw: ' \r\noriginal👩🏻‍🚀 ' }),
    { name: 'AbortError' });
  await assert.rejects(store.flush(name), { name: 'AbortError' });
  assert.equal(indexedDB.data.get(name), ' \r\noriginal👩🏻‍🚀 '); assert.equal(indexedDB.data.has(archive), false);
  await store.write(name, 'retry', { key: archive, raw: ' \r\noriginal👩🏻‍🚀 ' });
  assert.equal(await store.read(name), 'retry'); assert.equal(await store.read(archive), ' \r\noriginal👩🏻‍🚀 ');
});

test('旧读取的备份不能覆盖后来写入，备份重名不能破坏任一原稿', async () => {
  const { indexedDB, store } = setup();
  await store.write(name, 'original'); await store.write(name, 'newer');
  await assert.rejects(store.write(name, 'stale edit', { key: archive, raw: 'original' }), { name: 'StudioDraftConflictError' });
  assert.equal(indexedDB.data.get(name), 'newer'); assert.equal(indexedDB.data.has(archive), false);
  await store.write(archive, 'existing backup');
  await assert.rejects(store.write(name, 'replacement', { key: archive, raw: 'newer' }), { name: 'ConstraintError' });
  assert.equal(indexedDB.data.get(name), 'newer'); assert.equal(indexedDB.data.get(archive), 'existing backup');
});

test('迁移事务abort时不删localStorage；IDB打开和读取失败均抛原错误，不伪装空稿或fallback', async () => {
  const aborted = setup([[name, 'original']]); aborted.indexedDB.abortMode = 'readwrite';
  await assert.rejects(aborted.store.read(name), { name: 'AbortError' });
  assert.equal(aborted.localStorage.getItem(name), 'original'); assert.equal(aborted.indexedDB.data.has(name), false);
  assert.equal(await aborted.store.read(name), 'original');
  const denied = setup([[name, 'legacy']]);
  const security = new DOMException('denied', 'SecurityError'); denied.indexedDB.failOpen = security;
  await assert.rejects(denied.store.read(name), cause => cause === security);
  assert.equal(denied.localStorage.getItem(name), 'legacy');
  const readFailure = setup(); await readFailure.store.write(name, 'existing');
  const dataError = new DOMException('read failed', 'UnknownError'); readFailure.indexedDB.failRead = dataError;
  await assert.rejects(readFailure.store.read(name), cause => cause === dataError);
  assert.equal(readFailure.indexedDB.data.get(name), 'existing'); assert.equal(readFailure.localStorage.length, 0);
});

test('IDB quota原错误不触发localStorage降级或清日志，重试可恢复', async () => {
  const { indexedDB, localStorage, store } = setup([['vimix.studio.ai.receipt', 'paid']]);
  const quota = new DOMException('disk quota', 'QuotaExceededError'); indexedDB.failWrite = quota;
  await assert.rejects(store.write(name, 'draft'), cause => cause === quota);
  assert.equal(localStorage.getItem(name), null); assert.equal(localStorage.getItem('vimix.studio.ai.receipt'), 'paid');
  await store.write(name, 'retry'); assert.equal(await store.read(name), 'retry');
});

test('迁移原字节已改变或IDB已有不同原稿时保留双方且明确拒绝', async () => {
  const changed = setup([[name, 'legacy']]);
  changed.indexedDB.onCommit = tx => { if (tx.mode === 'readwrite') changed.localStorage.data.set(name, 'changed during migration'); };
  await assert.rejects(changed.store.read(name), { name: 'StudioDraftConflictError' });
  assert.equal(changed.localStorage.getItem(name), 'changed during migration'); assert.equal(changed.indexedDB.data.get(name), 'legacy');
  const conflicting = setup([[name, 'old legacy']]); conflicting.indexedDB.data.set(name, 'new IDB');
  await assert.rejects(conflicting.store.read(name), { name: 'StudioDraftConflictError' });
  assert.equal(conflicting.localStorage.getItem(name), 'old legacy'); assert.equal(conflicting.indexedDB.data.get(name), 'new IDB');
});

test('拒绝非studio namespace，不能经迁移或写入改动AI和媒体receipt', () => {
  const { store } = setup();
  for (const key of ['vimix.studio.ai.receipt', 'vimix.media.receipt', 'vimix.studio.v1:']) {
    assert.throws(() => store.read(key), TypeError); assert.throws(() => store.write(key, 'x'), TypeError);
  }
  assert.throws(() => store.write(name, 'x', { key: 'vimix.studio.ai.receipt', raw: 'x' }), TypeError);
  assert.throws(() => store.write(name, 'x', { key: name, raw: 'x' }), TypeError);
});

test('默认Node存储按实际localStorage对象缓存，不把新测试或新上下文写到旧Map', () => {
  const storageProperty = Object.getOwnPropertyDescriptor(globalThis, 'localStorage');
  const idbProperty = Object.getOwnPropertyDescriptor(globalThis, 'indexedDB');
  try {
    Object.defineProperty(globalThis, 'indexedDB', { configurable: true, value: undefined });
    const first = memoryStorage(), second = memoryStorage();
    Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: first });
    getStudioDraftStore().write(name, 'first');
    Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: second });
    getStudioDraftStore().write(name, 'second');
    assert.equal(first.getItem(name), 'first'); assert.equal(second.getItem(name), 'second');
  } finally {
    if (storageProperty) Object.defineProperty(globalThis, 'localStorage', storageProperty); else delete globalThis.localStorage;
    if (idbProperty) Object.defineProperty(globalThis, 'indexedDB', idbProperty); else delete globalThis.indexedDB;
  }
});

test('存储属性getter被拒绝时仍能创建store，读写才报告原SecurityError供页面展示', async () => {
  const previous = new Map(['localStorage', 'indexedDB'].map(key => [key, Object.getOwnPropertyDescriptor(globalThis, key)]));
  const security = new DOMException('blocked accessor', 'SecurityError');
  try {
    for (const denied of ['localStorage', 'indexedDB']) {
      Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: memoryStorage() });
      Object.defineProperty(globalThis, 'indexedDB', { configurable: true, value: studioIndexedDB() });
      Object.defineProperty(globalThis, denied, { configurable: true, get() { throw security; } });
      const store = getStudioDraftStore();
      assert.throws(() => store.read(name), cause => cause === security);
      assert.throws(() => store.write(name, 'new'), cause => cause === security);
      await assert.rejects(store.flush(name), cause => cause === security);
    }
  } finally {
    for (const [key, descriptor] of previous) {
      if (descriptor) Object.defineProperty(globalThis, key, descriptor); else delete globalThis[key];
    }
  }
});
