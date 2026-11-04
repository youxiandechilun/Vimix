/** Small transaction fake: writes are isolated until complete, abort rolls back, and requests can succeed before a later abort. */
export function studioIndexedDB() {
  const data = new Map(), log = [];
  const factory = { data, log, holdMode: null, held: null, abortMode: null,
    failOpen: null, failRead: null, failWrite: null, onCommit: null };
  let created = false, active = false;
  const waiting = [];
  const database = {
    objectStoreNames: { contains: () => created },
    createObjectStore() { created = true; }, close() {},
    transaction(_name, mode) {
      let snapshot, pending = 0, started = false, ended = false, finishing = false;
      const requests = [];
      const tx = { mode, error: null, oncomplete: null, onabort: null, onerror: null,
        objectStore() { return {
          get: name => request('get', name),
          put: (raw, name) => request('put', name, raw),
          add: (raw, name) => request('add', name, raw),
        }; },
        abort() {
          if (ended) throw new DOMException('inactive', 'InvalidStateError');
          ended = true; log.push(['abort', mode]);
          queueMicrotask(() => { tx.onabort?.({ target: tx }); next(); });
        },
        commit() {
          if (ended) return;
          if (factory.abortMode === mode) {
            factory.abortMode = null; tx.error = new DOMException('aborted after request success', 'AbortError'); tx.abort(); return;
          }
          ended = true;
          if (mode === 'readwrite') { data.clear(); for (const entry of snapshot) data.set(...entry); }
          log.push(['complete', mode]); factory.onCommit?.(tx);
          tx.oncomplete?.({ target: tx }); next();
        },
      };
      function next() { active = false; waiting.shift()?.(); }
      function finish() {
        if (ended || pending || finishing) return;
        finishing = true;
        setImmediate(() => {
          finishing = false;
          if (ended || pending) return;
          if (factory.holdMode === mode) { factory.holdMode = null; factory.held = tx; return; }
          tx.commit();
        });
      }
      function run(job) {
        queueMicrotask(() => {
          if (ended) return;
          const { req, kind, name, raw } = job;
          log.push([kind, name, raw]);
          let error = kind === 'get' ? factory.failRead : factory.failWrite;
          if (kind === 'get') factory.failRead = null; else factory.failWrite = null;
          if (!error && kind === 'add' && snapshot.has(name)) error = new DOMException('duplicate', 'ConstraintError');
          if (error) {
            req.error = error; tx.error = error;
            req.onerror?.({ target: req });
            if (!ended) { tx.onerror?.({ target: tx }); tx.abort(); }
            return;
          }
          if (kind === 'get') req.result = snapshot.get(name);
          else { snapshot.set(name, raw); req.result = name; }
          pending--; req.onsuccess?.({ target: req }); finish();
        });
      }
      function request(kind, name, raw) {
        if (ended) throw new DOMException('inactive', 'TransactionInactiveError');
        const req = { result: undefined, error: null, onsuccess: null, onerror: null };
        pending++;
        const job = { req, kind, name, raw };
        if (started) run(job); else requests.push(job);
        return req;
      }
      function start() {
        active = true; started = true; snapshot = new Map(data); log.push(['start', mode]);
        for (const job of requests) run(job);
        finish();
      }
      if (active) waiting.push(start); else { active = true; queueMicrotask(start); }
      return tx;
    },
  };
  factory.open = () => {
    const request = { result: database, transaction: null, error: null,
      onsuccess: null, onerror: null, onblocked: null, onupgradeneeded: null };
    queueMicrotask(() => {
      if (factory.failOpen) { request.error = factory.failOpen; request.onerror?.({ target: request }); return; }
      if (!created) request.onupgradeneeded?.({ target: request });
      request.onsuccess?.({ target: request });
    });
    return request;
  };
  return factory;
}

export function memoryStorage(entries = []) {
  const data = new Map(entries);
  return { data, get length() { return data.size; }, key: index => [...data.keys()][index] ?? null,
    getItem: name => data.get(name) ?? null, setItem: (name, raw) => { data.set(name, raw); },
    removeItem: name => { data.delete(name); } };
}

export async function until(predicate) {
  for (let index = 0; index < 100; index++) {
    if (predicate()) return;
    await new Promise(resolve => setImmediate(resolve));
  }
  throw Error('test transaction did not reach expected state');
}
