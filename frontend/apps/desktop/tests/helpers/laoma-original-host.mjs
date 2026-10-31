import { readFile, access } from "node:fs/promises";
import { createHash, randomUUID } from "node:crypto";
import vm from "node:vm";
import ts from "typescript";

export const originalRoot = process.env.LAOMA_ORIGINAL_ROOT?.trim() || null;
export async function hasOriginalArtifacts() {
  if (!originalRoot) return false;
  try { await Promise.all(["main.js","chunk-EHNCYQAV.js","chunk-7ZDGY5JI.js","chunk-5IELXOV3.js"].map(name=>access(`${originalRoot}/${name}`))); return true; }
  catch { return false; }
}
async function sourceFile(name, sha256) {
  if (!originalRoot) throw Error("Set LAOMA_ORIGINAL_ROOT to the verified original renderer directory");
  const buffer = await readFile(`${originalRoot}/${name}`);
  if (sha256 && createHash("sha256").update(buffer).digest("hex") !== sha256) throw Error(`Original source changed: ${name}`);
  return ts.createSourceFile(name, buffer.toString("utf8"), ts.ScriptTarget.ESNext, true);
}
function declarations(source, names) {
  const wanted = new Set(names), records = [];
  for (const statement of source.statements) {
    if ((ts.isFunctionDeclaration(statement) || ts.isClassDeclaration(statement)) && statement.name && wanted.has(statement.name.text)) {
      wanted.delete(statement.name.text); records.push(statement.getText(source));
    } else if (ts.isVariableStatement(statement)) {
      for (const item of statement.declarationList.declarations) if (wanted.has(item.name.getText(source))) {
        wanted.delete(item.name.getText(source)); records.push(`var ${item.getText(source)};`);
      }
    }
  }
  if (wanted.size) throw Error(`Original bindings absent: ${[...wanted].join(",")}`);
  return records.join("\n");
}
/** Executes only whitelisted pure bindings from verified shipped sources. No imports/bootstrap. */
export async function originalPureHost() {
  const directory = new URL("../../src/creation/", import.meta.url);
  const kernelManifest = JSON.parse(await readFile(new URL("laoma-kernel.manifest.json", directory), "utf8"));
  const mainManifest = JSON.parse(await readFile(new URL("laoma-director-engine.manifest.json", directory), "utf8"));
  const shared = await sourceFile("chunk-EHNCYQAV.js", kernelManifest.sourceSha256);
  const main = await sourceFile("main.js", mainManifest.sourceSha256);
  const sharedCode = declarations(shared, kernelManifest.bindings.map(item => item.name));
  let mainCode = declarations(main, mainManifest.bindings.map(item => item.name));
  mainCode = mainCode.replace(/async function _0\(e,t=er,n=\{\}\)/u, "async function _0(e,t,n={})");
  mainCode = mainCode.replace(/async function yC\(e,t=er\)/u, "async function yC(e,t)");
  if (/\b(?:window|document|localStorage|fetch|electron)\b/u.test(mainCode)) throw Error("Non-pure host reference selected");
  const token = await sourceFile("chunk-7ZDGY5JI.js", "af6e0c23da6bef1456d2896d2decea140bbc1d458307aaff4eab39a6722be1f4");
  const tokenCode = declarations(token, ["r"]).replace("function r(", "function bm(");
  const settingsCode = declarations(main, ["Ko", "ti", "Ki", "n0", "RM", "lA", "cA", "r0", "uA", "dA", "mA"]);
  const modelSource = await sourceFile("chunk-5IELXOV3.js", "e3182ff6b7f699c4c0d5d16aff072a0f1f80a8604279e832a1e0e58af1db79ef");
  const modelCode = declarations(modelSource, ["r", "o", "u", "g", "c", "l"]);
  const expression = `(() => {
    const shared = (() => { ${sharedCode}; return {${[...new Set([...Object.values(kernelManifest.api), ...kernelManifest.internalNamespace, "mn", "pn", "St"])].join(",")}}; })();
    const kernel = {${Object.entries(kernelManifest.api).map(([name, origin]) => `${name}:shared.${origin}`).join(",")}};
    const engine = (() => { const {${Object.entries(mainManifest.sharedImports).map(([alias, origin]) => `${origin}:${alias}`).join(",")}} = shared;
      ${tokenCode}\n${mainCode}; return {${Object.entries(mainManifest.api).map(([name, origin]) => `${name}:${origin}`).join(",")}}; })();
    const settings = (() => { const ns=shared.pn,wr=shared.mn,N1=shared.St; const nu=(()=>{${modelCode};return l;})(); ${settingsCode}; return { read:r0,recover:uA,pending:dA,save:mA,special:Ki,name:n0 }; })();
    return {kernel,engine,settings};
  })()`;
  return vm.runInNewContext(expression, { structuredClone, URL, crypto: { randomUUID } }, { timeout: 5000, filename: "verified-original-pure-functions.js" });
}
