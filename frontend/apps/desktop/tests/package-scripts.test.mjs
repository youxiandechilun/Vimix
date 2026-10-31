import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { test } from "node:test";

const frontend=resolve(import.meta.dirname,"../../..");
const read=path=>JSON.parse(readFileSync(resolve(frontend,path),"utf8"));

test("构建和测试的嵌套包管理器调用经Corepack使用仓库固定版本，不依赖全局PATH的pnpm",()=>{
  const workspace=read("package.json"),desktop=read("apps/desktop/package.json"),admin=read("apps/admin/package.json");
  assert.equal(workspace.packageManager,"pnpm@8.15.4");
  for(const manifest of [workspace,desktop,admin])for(const [name,command] of Object.entries(manifest.scripts)){
    assert.doesNotMatch(command,/(?:^|&&\s*)pnpm\b/,`${manifest.name}:${name}`);
    if(command.includes("pnpm"))assert.match(command,/corepack pnpm/);
  }
  for(const manifest of [desktop,admin])assert.equal(manifest.scripts.test,"node --test --test-concurrency=2");
  assert.match(desktop.scripts.build,/typecheck.*build:renderer.*build:electron/);
  assert.match(workspace.scripts.test,/@vimix\/admin test.*&&.*@vimix\/desktop test/);
});
