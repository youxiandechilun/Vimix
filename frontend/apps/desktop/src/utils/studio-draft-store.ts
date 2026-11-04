const PREFIX = "vimix.studio.v1:";
const DATABASE = "vimix.studio.drafts.v1";
const RECORDS = "drafts";

export interface StudioDraftArchive { key: string; raw: string }
export interface StudioDraftStore {
  read(name: string): string | null | Promise<string | null>;
  write(name: string, raw: string, archive?: StudioDraftArchive): void | Promise<void>;
  flush(name: string): Promise<void>;
}
interface Options { indexedDB: IDBFactory | null; localStorage: Storage | null }

function checkedName(name: string): void {
  if (!name.startsWith(PREFIX) || name.length === PREFIX.length) throw new TypeError("无效的创作草稿存储键");
}
function checkedWrite(name: string, raw: string, archive?: StudioDraftArchive): void {
  checkedName(name);
  if (typeof raw !== "string") throw new TypeError("创作草稿必须保留为原始文本");
  if (archive) {
    checkedName(archive.key);
    if (archive.key === name || typeof archive.raw !== "string") throw new TypeError("无效的创作草稿备份");
  }
}
function conflict(): Error {
  const cause = new Error("本机创作草稿在读取后发生变化，原记录已保留，请重新读取后再保存");
  cause.name = "StudioDraftConflictError";
  return cause;
}
function unavailable(): Error { return new Error("本机创作草稿存储不可用"); }

/** Only the no-IndexedDB environment uses synchronous storage (including Node tests). */
function synchronousStore(storage: Storage | null): StudioDraftStore {
  const required = () => { if (!storage) throw unavailable(); return storage; };
  return {
    read(name) { checkedName(name); return required().getItem(name); },
    write(name, raw, archive) {
      checkedWrite(name, raw, archive);
      const local = required();
      if (archive) {
        if (local.getItem(name) !== archive.raw || local.getItem(archive.key) !== null) throw conflict();
        // If the replacement fails, the original and its exact backup both remain.
        local.setItem(archive.key, archive.raw);
      }
      local.setItem(name, raw);
    },
    flush(name) { checkedName(name); return Promise.resolve(); },
  };
}

/** A request succeeding is insufficient: only transaction completion commits a draft. */
function transaction<T>(database: IDBDatabase, mode: IDBTransactionMode,
  work: (records: IDBObjectStore, result: (value: T) => void, fail: (cause: unknown) => void) => void): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const tx = database.transaction(RECORDS, mode);
    let value: T, failure: unknown;
    tx.oncomplete = () => resolve(value);
    tx.onabort = () => reject(failure ?? tx.error ?? new DOMException("创作草稿事务已中止", "AbortError"));
    tx.onerror = () => { failure ??= tx.error; };
    const fail = (cause: unknown) => {
      failure = cause;
      try { tx.abort(); } catch { reject(cause); }
    };
    try { work(tx.objectStore(RECORDS), result => { value = result; }, fail); }
    catch (cause) { fail(cause); }
  });
}

/** Isolated factories also let tests exercise real transaction ordering without touching user storage. */
export function createStudioDraftStore(options: Options): StudioDraftStore {
  const factory = options.indexedDB, legacy = options.localStorage;
  if (!factory) return synchronousStore(legacy);
  let opened: Promise<IDBDatabase> | undefined;
  let migration: Promise<void> | undefined;
  const tails = new Map<string, Promise<unknown>>();

  function database(): Promise<IDBDatabase> {
    if (opened) return opened;
    const pending = new Promise<IDBDatabase>((resolve, reject) => {
      const request = factory!.open(DATABASE, 1);
      let rejected = false, upgradeFailure: unknown;
      request.onupgradeneeded = () => {
        try { if (!request.result.objectStoreNames.contains(RECORDS)) request.result.createObjectStore(RECORDS); }
        catch (cause) { upgradeFailure = cause; request.transaction?.abort(); }
      };
      request.onerror = () => { rejected = true; reject(upgradeFailure ?? request.error ?? unavailable()); };
      request.onblocked = () => {
        rejected = true;
        reject(new DOMException("创作草稿数据库正在升级，请关闭旧版本窗口后重试", "VersionError"));
      };
      request.onsuccess = () => {
        const db = request.result;
        if (rejected) { db.close(); return; }
        db.onversionchange = () => { db.close(); opened = undefined; };
        resolve(db);
      };
    });
    opened = pending;
    void pending.catch(() => { if (opened === pending) opened = undefined; });
    return pending;
  }

  function get(db: IDBDatabase, name: string): Promise<string | null> {
    return transaction(db, "readonly", (records, result, fail) => {
      const request = records.get(name);
      request.onerror = () => fail(request.error ?? unavailable());
      request.onsuccess = () => {
        if (request.result === undefined) result(null);
        else if (typeof request.result === "string") result(request.result);
        else fail(new TypeError("本机创作草稿记录格式异常，原记录已保留"));
      };
    });
  }

  async function migrate(): Promise<void> {
    if (!legacy) return;
    // Snapshot keys before removing anything; receipts and other namespaces are never inspected.
    const entries: [string, string][] = [];
    for (let index = 0; index < legacy.length; index++) {
      const name = legacy.key(index);
      if (!name?.startsWith(PREFIX)) continue;
      const raw = legacy.getItem(name);
      if (raw !== null) entries.push([name, raw]);
    }
    if (!entries.length) return;
    const db = await database();
    for (const [name, raw] of entries) {
      await transaction<void>(db, "readwrite", (records, _result, fail) => {
        const request = records.get(name);
        request.onerror = () => fail(request.error ?? unavailable());
        request.onsuccess = () => {
          if (request.result !== undefined && request.result !== raw) { fail(conflict()); return; }
          if (request.result === undefined) records.add(raw, name);
        };
      });
      // A committed, independently verified copy must exist before any legacy byte is removed.
      if (await get(db, name) !== raw || legacy.getItem(name) !== raw) throw conflict();
      legacy.removeItem(name);
    }
  }

  function ready(): Promise<void> {
    if (migration) return migration;
    const pending = migrate();
    migration = pending;
    void pending.catch(() => { if (migration === pending) migration = undefined; });
    return pending;
  }

  function enqueue<T>(names: string[], action: () => Promise<T>): Promise<T> {
    const previous = [...new Set(names)].map(name => tails.get(name)).filter(value => value !== undefined);
    // Failed writes remain visible to their caller/flush, while a later explicit retry can recover.
    const pending = Promise.all(previous.map(value => value.catch(() => undefined))).then(action);
    for (const name of names) tails.set(name, pending);
    void pending.catch(() => undefined);
    return pending;
  }

  return {
    read(name) {
      checkedName(name);
      return enqueue([name], async () => { await ready(); return get(await database(), name); });
    },
    write(name, raw, archive) {
      checkedWrite(name, raw, archive);
      // Freeze the archive arguments as well as the raw string before entering an async queue.
      const savedArchive = archive ? { ...archive } : undefined;
      return enqueue(savedArchive ? [name, savedArchive.key] : [name], async () => {
        await ready();
        await transaction<void>(await database(), "readwrite", (records, _result, fail) => {
          if (!savedArchive) { records.put(raw, name); return; }
          const request = records.get(name);
          request.onerror = () => fail(request.error ?? unavailable());
          request.onsuccess = () => {
            if (request.result !== savedArchive.raw) { fail(conflict()); return; }
            // add prevents any existing backup from being silently overwritten.
            records.add(savedArchive.raw, savedArchive.key);
            records.put(raw, name);
          };
        });
      });
    },
    async flush(name) { checkedName(name); await tails.get(name); },
  };
}

let defaultStore: { factory: IDBFactory | null; storage: Storage | null; value: StudioDraftStore } | undefined;

export function getStudioDraftStore(): StudioDraftStore {
  let factory: IDBFactory | null, storage: Storage | null;
  try {
    factory = globalThis.indexedDB ?? null;
    storage = globalThis.localStorage ?? null;
  } catch (cause) {
    // Accessors themselves can throw SecurityError. Let the document hook report
    // the original storage failure during read/write instead of crashing setup.
    return {
      read() { throw cause; }, write() { throw cause; },
      flush() { return Promise.reject(cause); },
    };
  }
  if (!defaultStore || defaultStore.factory !== factory || defaultStore.storage !== storage)
    defaultStore = { factory, storage, value: createStudioDraftStore({ indexedDB: factory, localStorage: storage }) };
  return defaultStore.value;
}

export const read = (name: string) => getStudioDraftStore().read(name);
export const write = (name: string, raw: string, archive?: StudioDraftArchive) => getStudioDraftStore().write(name, raw, archive);
export const flush = (name: string) => getStudioDraftStore().flush(name);
