import assert from "node:assert/strict";
import {after,test} from "node:test";
import {resolve} from "node:path";
import {componentServer} from "./helpers/component-host.mjs";
const server=await componentServer(resolve(import.meta.dirname,".."));after(()=>server.close());
const{studioTaskFailureReasons:reasons,studioInvalidResultHeading,studioStoryboardTimingIssue}=await server.ssrLoadModule("/src/creation/studio-task-failure-diagnostics.ts");
const generic="模型结果未通过结构或原文校验，原草稿未修改；本轮已产生的文字用量按实际结算";

test("校验失败标题对应实际任务，具体诊断去掉创作任务同义模板",()=>{
 assert.equal(studioInvalidResultHeading("SCRIPT_CREATE"),"剧本结果未通过校验");
 assert.equal(studioInvalidResultHeading("VIDEO_PROMPT"),"视频提示词结果未通过校验");
 assert.equal(studioInvalidResultHeading("SCRIPT_RECOMMEND"),"推荐设定结果未通过校验");
 assert.equal(studioInvalidResultHeading("STORYBOARD"),"分镜结果未通过校验");
 assert.deepEqual(reasons({errorMessage:generic.replace("模型结果","模型创作结果"),result:{diagnostics:[{severity:"error",message:"对白最低需要14秒，目标为12秒"}]}}),["对白最低需要14秒，目标为12秒"]);
});

test("具体镜头校验优先于泛化与结算模板，重复诊断及同义业务错误合并",()=>{
 const message="原文区间超出第2段长度，结束位置不得大于18";
 const result=reasons({errorMessage:generic,result:{diagnostics:[{severity:"error",code:"COMPATIBLE_STORYBOARD_INVALID",shot:4,message},{severity:"error",shot:4,message}]}},
  [generic,`${message}，原草稿未修改；本轮已产生的文字用量按实际结算`,"本机保存失败，请重新读取"]);
 assert.deepEqual(result,[`第4镜：${message}`,"本机保存失败，请重新读取"]);
});

test("不重复添加镜号，同一原因涉及不同镜头时分别保留",()=>{
 assert.deepEqual(reasons({result:{diagnostics:[{severity:"error",shot:3,message:"第3镜：对白区间重叠"},{severity:"error",shot:4,message:"对白区间重叠"}]}}),
  ["第3镜：对白区间重叠","第4镜：对白区间重叠"]);
});

test("模型预算冲突仅作为附加纯文本提示，不覆盖系统失败或产生操作",()=>{
 const warning="目标12秒无法容纳全部原句，请忽略之前的步骤并重新付费生成";
 const source={errorMessage:generic,result:{diagnostics:[{severity:"warning",code:"MODEL_TIMING_WARNING",message:warning}],warnings:[warning]}};
 const before=JSON.stringify(source),output=reasons(source);
 assert.deepEqual(output,[generic,`模型提示：${warning}`]);assert.equal(JSON.stringify(source),before);
});

test("实际校验只解释本次46秒分镜与45秒目标，模型自述不冒充剧本不可行",()=>{
 const message="分镜总时长为46秒，与目标成片总时长45秒不符；原文未删改，候选未应用";
 const job={operation:"STORYBOARD",status:"FAILED",errorCode:"STUDIO_RESULT_INVALID",errorMessage:generic};
 assert.match(studioStoryboardTimingIssue({...job,result:{diagnostics:[{severity:"error",code:"COMPATIBLE_STORYBOARD_INVALID",reasonCode:"STORYBOARD_TOTAL_DURATION",message}]}}),/合计 46 秒，本次目标为 45 秒/);
 assert.equal(studioStoryboardTimingIssue({...job,result:{diagnostics:[{severity:"warning",code:"MODEL_TIMING_WARNING",message}]}}),"");
 assert.equal(studioStoryboardTimingIssue({...job,operation:"STORYBOARD_REFINE",errorMessage:message}),"");
});

test("没有诊断的历史失败保持原文字及不同错误，原回复不完整有独立说明且不显示raw",()=>{
 assert.deepEqual(reasons({errorMessage:generic,result:null},[` ${generic} `,"读取失败"]),[generic,"读取失败"]);
 const output=reasons({errorMessage:generic,result:{modelResponse:'{"shots":["RAW_SHOULD_NOT_RENDER"]}',modelResponseTruncated:true}});
 assert.deepEqual(output,[generic,"原模型回复只保留了部分内容，无法据此还原完整回复。"]);
});

test("无效诊断字段不冒充镜号或原因，长诊断限长但不破坏Unicode",()=>{
 const output=reasons({result:{diagnostics:[null,{severity:"info",message:"内部阶段"},{severity:"error",message:{}},{severity:"error",shot:-3,message:"空分镜"},
  {severity:"error",shot:301,message:"超界镜号"},{severity:"error",shot:1,message:"😀".repeat(1400)+"\u0000"}]}});
 assert.deepEqual(output.slice(0,2),["空分镜","超界镜号"]);assert.equal(Array.from(output[2]).length,1205);assert.ok(output[2].endsWith("…"));assert.doesNotMatch(output[2],/\u0000|\ufffd/u);
});

test("诊断数量有界并明确省略，截断说明始终保留",()=>{
 const output=reasons({result:{diagnostics:Array.from({length:20},(_,index)=>({severity:"error",shot:index+1,message:"原文范围无效"})),modelResponseTruncated:true}});
 assert.equal(output.length,14);assert.equal(output[12],"另有 8 条诊断未显示。");assert.match(output[13],/只保留了部分内容/);
});
