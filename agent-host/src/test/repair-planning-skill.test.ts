import assert from "node:assert/strict";
import { readFile, writeFile } from "node:fs/promises";
import path from "node:path";
import { test } from "node:test";
import { parseUnitRequest } from "../contracts.js";
import { harness, object } from "./sdk-test-harness.js";

test("修复策划首轮预载真实切镜与预算规则，保留文字约束且不拉图或暴露媒体工具",{timeout:15_000},async context=>{
  let requests=0;
  const skillName="vimix-reference-recreation";
  const source=await readFile(new URL("../../skills/vimix-reference-recreation.md",import.meta.url),"utf8");
  const fixture=await harness(context,(body,_request,response)=>{
    requests++;
    const messages=(body.messages as unknown[]).map(object),system=messages.filter(message=>message.role==="system").map(message=>String(message.content)).join("\n");
    const all=messages.map(message=>typeof message.content==="string"?message.content:Array.isArray(message.content)?message.content.map(part=>String(object(part).text??"")).join("\n"):"").join("\n");
    assert.ok(system.includes("证据抽帧、时间锚点都不各自等于一个付费视频任务"));
    assert.ok(system.includes("maxShots 是本次完整方案的执行镜头总数上限，不是每批上限"));
    assert.ok(system.includes("不扩大费用授权"));
    assert.ok(system.includes("以新素材为准"),"保留已确认替换素材的固有外观优先级");
    assert.ok(all.includes('"maxShots":3')&&all.includes('"targetDurationMs":14000'));
    assert.ok(all.includes('"remainingBudgetMicro":12000000'));
    assert.ok(!all.includes("data:image/"));
    const names=(body.tools as unknown[]).map(value=>String(object(object(value).function).name));
    assert.ok(names.includes("vimix_plan_save_batch"));
    assert.ok(!names.some(name=>name.includes("asset_inspect")||name.includes("generate")||name.includes("confirm")));
    const frame=(delta:object,finish:string|null)=>`data: ${JSON.stringify({id:"repair-skill-fixture",choices:[{index:0,delta,finish_reason:finish}]})}\n\n`;
    response.writeHead(200,{"Content-Type":"text/event-stream"});
    response.end(frame({role:"assistant",content:"按真实切镜和原预算细化连续动作。"},null)+frame({},"stop")+"data: [DONE]\n\n");
  });
  await writeFile(path.join(path.dirname(fixture.unitsRoot),`${skillName}.md`),source);
  await fixture.runner.run(parseUnitRequest({unitId:"u_repair_planning_skill",unitToken:"sdk-test-unit",billingAccount:"user:42",purpose:"CHAT",
    instructions:"仅按已冻结上下文修复文字方案，沿用原目标及额度。",
    text:JSON.stringify({vimix_project_context:{automaticRepair:{sourceTaskId:10,originalBudgetMicro:20000000,remainingBudgetMicro:12000000,maxShots:3,targetDurationMs:14000,
      failureReports:[{message:"动作接触对象与原要求不同，片段过短未完成动作"}]},referenceEvidence:{physicalShots:[{startMs:0,endMs:10000},{startMs:10000,endMs:14000}]},mediaWorkflow:{video:{available:true,maxDurationSeconds:6}}}}),
    tools:["vimix_plan_save_batch"],skillNames:[skillName],maxSteps:2,
    route:{adapter:"openai-completions",model:"repair-planning-fixture",baseUrl:fixture.baseUrl,apiKey:"sdk-fixture-key",contextWindow:32000,maxOutputTokens:4096,reasoningEffort:"high",supportedReasoningEfforts:["high"]}}));
  await fixture.assertClean();assert.equal(requests,1);assert.equal(fixture.results[0]?.body.status,"completed");
  assert.equal(fixture.callbacks.some(callback=>callback.pathname.includes("/tools/")),false);
});

test("普通首次总体与详细参考方案都预载物理切镜预算，不依赖自动返工上下文",{timeout:15_000},async context=>{
  for(const skillName of ["vimix-quick-plan","vimix-reference-recreation"]) {
    let requests=0;
    const source=await readFile(new URL(`../../skills/${skillName}.md`,import.meta.url),"utf8");
    const fixture=await harness(context,(body,_request,response)=>{
      requests++;
      const messages=(body.messages as unknown[]).map(object);
      const system=messages.filter(message=>message.role==="system").map(message=>String(message.content)).join("\n");
      const all=messages.map(message=>typeof message.content==="string"?message.content:Array.isArray(message.content)?message.content.map(part=>String(object(part).text??"")).join("\n"):"").join("\n");
      assert.ok(system.includes("actualPhysicalShots")&&system.includes("referenceExecutionBudget"));
      assert.ok(system.includes("recommendedMaxShots")&&(system.includes("不是费用授权")||system.includes("不代表费用授权")));
      assert.ok(system.includes("用户本轮明确改切镜")||system.includes("本轮用户明确改切镜"));
      assert.ok(all.includes('"recommendedMaxShots":3')&&all.includes('"targetDurationMs":14000'));
      assert.ok(all.includes('"actualPhysicalShots":[{"startMs":0,"endMs":10000},{"startMs":10000,"endMs":14000}]'));
      assert.ok(!all.includes('"automaticRepair":')&&!all.includes("data:image/"));
      const names=(body.tools as unknown[]).map(value=>String(object(object(value).function).name));
      assert.ok(!names.some(name=>name.includes("asset_inspect")||name.includes("generate")||name.includes("confirm")));
      const frame=(delta:object,finish:string|null)=>`data: ${JSON.stringify({id:"normal-reference-skill-fixture",choices:[{index:0,delta,finish_reason:finish}]})}\n\n`;
      response.writeHead(200,{"Content-Type":"text/event-stream"});
      response.end(frame({role:"assistant",content:"保留真实切镜，在同镜头内连续编排动作。"},null)+frame({},"stop")+"data: [DONE]\n\n");
    });
    await writeFile(path.join(path.dirname(fixture.unitsRoot),`${skillName}.md`),source);
    await fixture.runner.run(parseUnitRequest({unitId:`u_normal_${skillName.replaceAll("-","_")}`,unitToken:"sdk-test-unit",billingAccount:"user:42",purpose:"CHAT",
      instructions:"按已附文字资料保存首次参考方案，不生成媒体。",
      text:JSON.stringify({vimix_project_context:{actualPhysicalShots:[{startMs:0,endMs:10000},{startMs:10000,endMs:14000}],
        referenceExecutionBudget:{available:true,targetDurationMs:14000,maxShotDurationMs:6000,recommendedMaxShots:3},referenceText:{visualParagraphs:Array.from({length:6},(_,i)=>({content:`动作阶段${i+1}`}))}}}),
      tools:[skillName==="vimix-quick-plan"?"vimix_story_plan_save":"vimix_plan_save_batch"],skillNames:[skillName],maxSteps:2,
      route:{adapter:"openai-completions",model:"normal-reference-fixture",baseUrl:fixture.baseUrl,apiKey:"sdk-fixture-key",contextWindow:32000,maxOutputTokens:4096,reasoningEffort:"high",supportedReasoningEfforts:["high"]}}));
    await fixture.assertClean();assert.equal(requests,1);assert.equal(fixture.results[0]?.body.status,"completed");
  }
});

test("普通CANVAS_PLAN预载连续构图失败的运动包络纠错，不删动作或改验收结论",{timeout:15_000},async context=>{
  const skillName="vimix-reference-recreation";
  const source=await readFile(new URL("../../skills/vimix-reference-recreation.md",import.meta.url),"utf8");
  let requests=0;
  const fixture=await harness(context,(body,_request,response)=>{
    requests++;
    const messages=(body.messages as unknown[]).map(object);
    const system=messages.filter(message=>message.role==="system").map(message=>String(message.content)).join("\n");
    const all=messages.map(message=>typeof message.content==="string"?message.content:Array.isArray(message.content)?message.content.map(part=>String(object(part).text??"")).join("\n"):"").join("\n");
    for(const rule of ["普通 CANVAS_PLAN 和自动修复都要使用 generationRepairEvidence","连续出现同类 FRAMING 失败",
      "更宽的初始景别","略高的安全机位","更小的起始主体占比","最大站直后的头顶位置、手臂活动范围",
      "原动作、时长和物理切镜不变","局部特写保留其叙事用途","不得删除抬身、后退、抓袖","不得把 FAIL 改成 PASS"])
      assert.ok(system.includes(rule),rule);
    assert.ok(all.includes('"generationRepairEvidence":[')&&all.includes('"FRAMING":"FAIL"'));
    assert.ok(all.includes('"CONTINUITY":"UNCERTAIN"')&&all.includes('"AUDIO":"PASS"'));
    assert.ok(!all.includes('"automaticRepair":')&&!all.includes("data:image/"));
    assert.ok(all.includes('"targetDurationMs":14000')&&all.includes('"recommendedMaxShots":3'));
    const names=(body.tools as unknown[]).map(value=>String(object(object(value).function).name));
    assert.deepEqual(names.filter(name=>name.startsWith("vimix_")),["vimix_plan_save_batch"]);
    assert.ok(!names.some(name=>name.includes("asset_inspect")||name.includes("generate")||name.includes("confirm")));
    const frame=(delta:object,finish:string|null)=>`data: ${JSON.stringify({id:"framing-correction-fixture",choices:[{index:0,delta,finish_reason:finish}]})}\n\n`;
    response.writeHead(200,{"Content-Type":"text/event-stream"});
    response.end(frame({role:"assistant",content:"根据真实构图失败反馈重新规划动态安全边界，保留原动作与切镜。"},null)+frame({},"stop")+"data: [DONE]\n\n");
  });
  await writeFile(path.join(path.dirname(fixture.unitsRoot),`${skillName}.md`),source);
  await fixture.runner.run(parseUnitRequest({unitId:"u_normal_framing_correction",unitToken:"sdk-test-unit",billingAccount:"user:42",purpose:"CHAT",
    instructions:"普通CANVAS_PLAN文字规划入口，按原要求与公开验收反馈纠正新方案，不生成媒体。",
    text:JSON.stringify({vimix_project_context:{actualPhysicalShots:[{startMs:0,endMs:10000},{startMs:10000,endMs:14000}],
      referenceExecutionBudget:{available:true,targetDurationMs:14000,maxShotDurationMs:6000,recommendedMaxShots:3},
      generationRepairEvidence:[21,23].map(taskId=>({taskId,state:"REWORK",previousProposalPrompt:"近景，头顶留15%余量，随后抬身、后退并抓袖。",
        report:{FRAMING:"FAIL",ACTION:"UNCERTAIN",CONTINUITY:"UNCERTAIN",IDENTITY:"PASS",AUDIO:"PASS",issues:["人物抬身时头顶越过画面边界"]}}))}}),
    tools:["vimix_plan_save_batch"],skillNames:[skillName],maxSteps:2,
    route:{adapter:"openai-completions",model:"framing-correction-fixture",baseUrl:fixture.baseUrl,apiKey:"sdk-fixture-key",contextWindow:32000,maxOutputTokens:4096,reasoningEffort:"high",supportedReasoningEfforts:["high"]}}));
  await fixture.assertClean();assert.equal(requests,1);assert.equal(fixture.results[0]?.body.status,"completed");
  assert.equal(fixture.callbacks.some(callback=>callback.pathname.includes("/tools/")),false);
});
