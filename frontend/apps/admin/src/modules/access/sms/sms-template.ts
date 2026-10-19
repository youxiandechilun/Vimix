export type SmsValueSource = "phone" | "code" | "content" | "sender" | "secret" | "bearerSecret" | "constant";
export interface SmsField { name: string; source: SmsValueSource; constant: string }
export interface SmsTemplate { supported: boolean; fields: SmsField[]; queryFields: SmsField[]; headers: SmsField[] }
export const smsValueLabels: Record<SmsValueSource, string> = {
  phone: "接收手机号", code: "验证码", content: "短信正文", sender: "短信签名", secret: "服务凭据", bearerSecret: "授权凭据", constant: "固定文字",
};
const valueTemplates: Record<Exclude<SmsValueSource, "constant">, string> = {
  phone: "{phone}", code: "{code}", content: "{content}", sender: "{sender}", secret: "{secret}", bearerSecret: "Bearer {secret}",
};
export const smsSources: SmsValueSource[] = ["phone", "code", "content", "sender", "secret", "bearerSecret", "constant"];
function field(name: string, value: string): SmsField | null {
  const source = Object.entries(valueTemplates).find(([, template]) => value === template)?.[0];
  if (source === "phone" || source === "code" || source === "content" || source === "sender" || source === "secret" || source === "bearerSecret") return { name, source, constant: "" };
  return /[{}\r\n]/.test(value) ? null : { name, source: "constant", constant: value };
}
export function defaultSmsFields(): SmsField[] {
  return [{ name: "mobile", source: "phone", constant: "" }, { name: "code", source: "code", constant: "" }, { name: "signName", source: "sender", constant: "" }];
}
export function readSmsTemplate(method: string, contentType: string, body: string, headers: string, url: string): SmsTemplate {
  const unsupported: SmsTemplate = { supported: false, fields: [], queryFields: [], headers: [] };
  if (!["GET", "POST"].includes(method) || !["JSON", "FORM", "NONE"].includes(contentType) || /[{}]/.test(smsGatewayBase(url))) return unsupported;
  const parameters: SmsField[] = [];
  const queryFields: SmsField[] = [];
  try {
    const query = url.includes("?") ? url.slice(url.indexOf("?") + 1).split("#")[0] ?? "" : "";
    for (const [name, value] of new URLSearchParams(query)) {
      const item = field(name, value);
      if (!item || queryFields.some((existing) => existing.name === name)) return unsupported;
      queryFields.push(item);
    }
    if (body && contentType === "JSON") {
      const parsed: unknown = JSON.parse(body);
      if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) return unsupported;
      for (const [name, value] of Object.entries(parsed)) {
        if (typeof value !== "string") return unsupported;
        const item = field(name, value);
        if (!item) return unsupported;
        parameters.push(item);
      }
    } else if (body && contentType === "FORM") {
      for (const [name, value] of new URLSearchParams(body)) {
        const item = field(name, value);
        if (!item || parameters.some((existing) => existing.name === name)) return unsupported;
        parameters.push(item);
      }
    } else if (body) return unsupported;
  } catch { return unsupported; }
  const headerFields: SmsField[] = [];
  for (const line of headers.split("\n").filter((line) => line.trim())) {
    const index = line.indexOf(":");
    if (index < 1) return unsupported;
    const item = field(line.slice(0, index).trim(), line.slice(index + 1).trim());
    if (!item) return unsupported;
    headerFields.push(item);
  }
  if (validateSmsFields(parameters) || validateSmsFields(queryFields) || validateSmsFields(headerFields, true)) return unsupported;
  return { supported: true, fields: parameters, queryFields, headers: headerFields };
}
export function smsFieldValue(item: SmsField): string { return item.source === "constant" ? item.constant : valueTemplates[item.source]; }
export function smsBody(fields: SmsField[], contentType: string): string {
  if (contentType === "NONE") return "";
  if (contentType === "FORM") return parameterString(fields);
  return JSON.stringify(Object.fromEntries(fields.map((item) => [item.name.trim(), smsFieldValue(item)])));
}
function parameterString(fields: SmsField[]): string {
  return fields.map((item) => `${encodeURIComponent(item.name.trim())}=${item.source === "constant" ? encodeURIComponent(item.constant) : item.source === "bearerSecret" ? "Bearer%20{secret}" : smsFieldValue(item)}`).join("&");
}
export function smsGatewayBase(url: string): string { return url.split("?")[0]?.split("#")[0] ?? ""; }
export function smsGatewayUrl(url: string, fields: SmsField[]): string {
  const parameters = parameterString(fields);
  const fragment = url.includes("#") ? `#${url.split("#").slice(1).join("#")}` : "";
  return `${smsGatewayBase(url)}${parameters ? `?${parameters}` : ""}${fragment}`;
}
export function replaceSmsGatewayBase(base: string, current: string): string {
  return `${base.trim()}${current.includes("?") ? `?${current.split("?").slice(1).join("?")}` : ""}`;
}
export function smsHeaders(fields: SmsField[]): string { return fields.map((item) => `${item.name.trim()}: ${smsFieldValue(item)}`).join("\n"); }
export function validateSmsFields(fields: SmsField[], headers = false): string {
  const names = new Set<string>();
  for (const item of fields) {
    const name = item.name.trim();
    if (!name) return headers ? "请填写每项请求头的名称" : "请填写每项发送参数的名称";
    if (headers && !/^[!#$%&'*+.^_`|~\w-]+$/.test(name)) return "请求头名称包含不支持的字符，请与服务商提供的名称核对";
    const key = headers ? name.toLowerCase() : name;
    if (names.has(key)) return "存在重复名称，请修改或移除重复项";
    if (item.source === "constant" && /[{}\r\n]/.test(item.constant)) return "固定文字不能包含换行或模板符号，请通过内容选项选择动态信息";
    names.add(key);
  }
  return "";
}
