import { readFile } from "node:fs/promises";
import { existsSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { createRenderer, h, nextTick, ref } from "vue";
import { parse, compileScript } from "vue/compiler-sfc";
import { createServer, transformWithEsbuild } from "vite";

/** 编译真实 SFC 为客户端 render，在轻量宿主中触发控件；不依赖快照或源代码字符串断言。 */
export async function componentServer(root, compilerOptions = {}) {
  return createServer({ root, configFile: false, appType: "custom", logLevel: "silent",
    plugins: [{ name: "component-behavior-test", async load(id) {
      if (!id.endsWith(".vue")) return;
      const { descriptor } = parse(await readFile(id, "utf8"), { filename: id });
      const script = compileScript(descriptor, { id, inlineTemplate: true, templateOptions: { compilerOptions },
        fs: { fileExists: existsSync, readFile: path => readFileSync(path, "utf8") } });
      return (await transformWithEsbuild(script.content, `${id}.ts`, { loader: "ts" })).code;
    } }], resolve: { alias: { "@": resolve(root, "src") } },
    server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
}

export async function mountComponent(context, component, initialProps, { plugins = [] } = {}) {
  const listeners = new Map();
  const windowListeners = new Map();
  class Element {
    constructor(tag = "host", text = "") { this.tag = tag; this.text = text; this.props = {}; this.children = []; this.parent = null; this.style = {}; this.classList = { add() {}, remove() {} }; }
    get ownerDocument() { return document; }
    get tagName() { return this.tag.toUpperCase(); }
    get options() { return this.children.filter(child => child.tag === "option"); }
    get value() { return this.props.value ?? this.text; }
    set value(value) { this.props.value = value; }
    getRootNode() { return document; }
    contains(node) { return this === node || this.children.some(child => child.contains(node)); }
    getClientRects() { return [1]; }
    getBoundingClientRect() { return this.bounds ?? { left: 100, right: 130, top: 80, bottom: 110, width: this.props.role === "menu" ? 174 : 30, height: this.props.role === "menu" ? 86 : 30 }; }
    closest() { return null; }
    querySelector() { return walk(this).find(node => ["button", "input", "textarea", "select"].includes(node.tag)) ?? null; }
    querySelectorAll() { return walk(this).filter(node => ["button", "input", "textarea", "select"].includes(node.tag) && !node.props.disabled); }
    focus() { document.activeElement = this; }
    setAttribute(name, value) { this.props[name] = value; }
    removeAttribute(name) { delete this.props[name]; }
    pause() {}
    load() {}
    addEventListener() {}
    removeEventListener() {}
  }
  const body = new Element("body");
  const document = { activeElement: null, body, createElement: tag => new Element(tag),
    addEventListener(name, callback) { if (!listeners.has(name)) listeners.set(name, new Set()); listeners.get(name).add(callback); },
    removeEventListener(name, callback) { listeners.get(name)?.delete(callback); } };
  const previous = new Map();
  for (const [key, value] of Object.entries({ document, Document: class Document {}, ShadowRoot: class ShadowRoot {}, HTMLElement: Element, requestAnimationFrame: callback => setImmediate(callback), cancelAnimationFrame: handle => clearImmediate(handle),
    ...(globalThis.ResizeObserver ? {} : { ResizeObserver: class { observe() {} unobserve() {} disconnect() {} } }),
    window: { innerWidth: 1280, innerHeight: 720,
      addEventListener(name, callback) { if (!windowListeners.has(name)) windowListeners.set(name, new Set()); windowListeners.get(name).add(callback); },
      removeEventListener(name, callback) { windowListeners.get(name)?.delete(callback); },
      getComputedStyle: () => ({ transitionDelay: "0s", transitionDuration: "0s", animationDelay: "0s", animationDuration: "0s" }) } })) {
    previous.set(key, Object.getOwnPropertyDescriptor(globalThis, key));
    Object.defineProperty(globalThis, key, { configurable: true, writable: true, value });
  }
  const renderer = createRenderer({
    createElement: tag => new Element(tag), createText: text => new Element("#text", text), createComment: text => new Element("#comment", text),
    setText(node, text) { node.text = text; }, setElementText(node, text) { node.text = text; node.children = []; },
    patchProp(node, key, old, value) { node.props[key] = value; }, setScopeId() {},
    insert(node, parent, anchor) { if (node.parent) node.parent.children.splice(node.parent.children.indexOf(node), 1); node.parent = parent;
      const index = anchor ? parent.children.indexOf(anchor) : -1; if (index < 0) parent.children.push(node); else parent.children.splice(index, 0, node); },
    remove(node) { if (node.parent) node.parent.children.splice(node.parent.children.indexOf(node), 1); node.parent = null; },
    parentNode: node => node.parent, nextSibling: node => node.parent?.children[node.parent.children.indexOf(node) + 1] ?? null,
    querySelector: selector => selector === "body" ? body : null,
  });
  const props = ref(initialProps);
  const host = new Element();
  const app = renderer.createApp({ setup: () => () => h(component, props.value) });
  let disposed = false, mounted = false;
  const dispose = async () => {
    if (disposed) return;
    disposed = true;
    try { if (mounted) app.unmount(); await settle(); await settle(); }
    finally { for (const [key, descriptor] of previous) {
      if (descriptor) Object.defineProperty(globalThis, key, descriptor); else delete globalThis[key];
    } }
  };
  context.after(dispose);
  try { for (const plugin of plugins) app.use(plugin); app.mount(host); mounted = true; await settle(); }
  catch (cause) { await dispose(); throw cause; }
  return { host, body, props, nodes: () => [...walk(host), ...walk(body)],
    key(key) { for (const callback of listeners.get("keydown") ?? []) callback({ key, preventDefault() {} }); },
    documentEvent(name, event) { for (const callback of listeners.get(name) ?? []) callback(event); },
    windowEvent(name) { for (const callback of windowListeners.get(name) ?? []) callback(); },
    listenerCount: name => listeners.get(name)?.size ?? 0 };
}

export function walk(node) { return [node, ...node.children.flatMap(walk)]; }
export function textOf(node) { return node.tag === "#comment" ? "" : node.text + node.children.map(textOf).join(""); }
export async function click(node) {
  if (!node || node.props.disabled) return false;
  const handlers = Array.isArray(node.props.onClick) ? node.props.onClick : [node.props.onClick];
  for (const handler of handlers) handler?.({ target: node, currentTarget: node, stopPropagation() {}, preventDefault() {} });
  await settle();
  return true;
}
export const settle = async () => { await nextTick(); await new Promise(resolve => setImmediate(resolve)); };
