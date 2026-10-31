import { access,readFile } from "node:fs/promises";
import { createHash,randomUUID } from "node:crypto";
import vm from "node:vm";
import ts from "typescript";
import { originalRoot as root } from "./laoma-original-host.mjs";

export async function hasOriginalAssetArtifacts(includeModels=true){if(!root)return false;try{await Promise.all(["main.js","chunk-EHNCYQAV.js",...(includeModels?["chunk-5IELXOV3.js"]:[])].map(name=>access(`${root}/${name}`)));return true;}catch{return false;}}
const hash=value=>createHash("sha256").update(value).digest("hex");
async function selected(name,sha,records){
  if(!root)throw Error("Set LAOMA_ORIGINAL_ROOT to the verified original renderer directory");
  const bytes=await readFile(`${root}/${name}`);if(hash(bytes)!==sha)throw Error(`Original source changed: ${name}`);
  const source=ts.createSourceFile(name,bytes.toString("utf8"),ts.ScriptTarget.ESNext,true),wanted=new Map(records.map(item=>[item.name,item])),code=[];
  function take(node,variable=false){const item=wanted.get(node.name?.getText(source));if(!item)return;const raw=node.getText(source);
    if(hash(raw)!==item.originalDeclarationSha256||Buffer.byteLength(source.text.slice(0,node.getStart(source)))!==item.originalUtf8Offset)throw Error(`Original declaration changed: ${name}:${item.name}`);
    wanted.delete(item.name);code.push(variable?`var ${raw};`:raw);
  }
  for(const node of source.statements){if(ts.isFunctionDeclaration(node)||ts.isClassDeclaration(node))take(node);else if(ts.isVariableStatement(node))for(const declaration of node.declarationList.declarations)take(declaration,true);}
  if(wanted.size)throw Error(`Original bindings missing: ${[...wanted.keys()]}`);return code.join("\n");
}
/** Only manifest-whitelisted declarations run in this isolated VM. No imports or bootstrap. */
export async function originalAssetPureHost(manifestName="laoma-asset-extraction.manifest.json"){
  const manifest=JSON.parse(await readFile(new URL(`../../src/creation/${manifestName}`,import.meta.url),"utf8"));
  const [shared,main,models]=await Promise.all([
    selected("chunk-EHNCYQAV.js",manifest.sourceSha256.shared,manifest.sharedBindings),
    selected("main.js",manifest.sourceSha256.main,manifest.mainBindings),
    manifest.modelBindings?selected("chunk-5IELXOV3.js",manifest.sourceSha256.models,manifest.modelBindings):Promise.resolve(null),
  ]);
  const namespace=[...new Set([...Object.values(manifest.sharedImports),...Object.values(manifest.sharedApi)])];
  const expression=`(()=>{
    const shared=(()=>{${shared};return {${namespace.join(",")}};})();
    const engine=(()=>{const {${Object.entries(manifest.sharedImports).map(([alias,origin])=>`${origin}:${alias}`).join(",")}}=shared;${main};return {${Object.entries(manifest.mainApi).map(([name,origin])=>`${name}:${origin}`).join(",")}};})();
    const models=${models?`(()=>{${models};return {isOriginalAssetFastModel:l,originalAssetOutputTokens:E};})()`:"{}"};
    return {...engine,...models,${Object.entries(manifest.sharedApi).map(([name,origin])=>`${name}:shared.${origin}`).join(",")}};
  })()`;
  return vm.runInNewContext(expression,{structuredClone,URL,crypto:{randomUUID}},{timeout:5000,filename:"verified-original-asset-functions.js"});
}
