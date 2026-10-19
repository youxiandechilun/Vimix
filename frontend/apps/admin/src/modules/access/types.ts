export type AccessMethod = "PASSWORD" | "EMAIL" | "PHONE";
export type MessageChannel = "EMAIL" | "SMS";
export type MessageProvider = "NONE" | "DEV_MAILBOX" | "SMTP" | "HTTP_SMS";
export interface MethodRow { method: AccessMethod; enabled: boolean }
export interface ChannelRow {
  channel: MessageChannel; provider: MessageProvider; status: "UNCONFIGURED" | "UNVERIFIED" | "VERIFIED" | "FAILED";
  sender: string | null; secretEnv: string | null; configJson: string | null; lastTestAt: string | null; lastTestResult: string | null;
}
export interface PolicyRow { codeLength: number; ttlSeconds: number; resendSeconds: number; maxAttempts: number }
export interface AccessConfig { methods: MethodRow[]; channels: ChannelRow[]; policy: PolicyRow }
export interface DevMail { id: number; channel: MessageChannel; target: string; content: string; createdAt: string }
export interface SmtpConfig { host: string; port: number; security: string; username: string | null; fromName: string | null }
export interface SmsConfig {
  url: string; method: string; contentType: string; headers: Record<string, string>; body: string | null; successContains: string | null;
}
export interface ChannelInput {
  provider: MessageProvider; sender: string | null; secretEnv: string | null; config: SmtpConfig | SmsConfig | null; reason: string;
}
export const methodLabels: Record<AccessMethod, string> = {
  PASSWORD: "账号密码注册", EMAIL: "邮箱验证码注册与登录", PHONE: "手机号验证码注册与登录",
};
export const channelLabels: Record<MessageChannel, string> = { EMAIL: "邮件", SMS: "短信" };
export const providerLabels: Record<MessageProvider, string> = {
  NONE: "未配置", DEV_MAILBOX: "本机开发信箱", SMTP: "SMTP 邮件", HTTP_SMS: "HTTP 短信网关",
};
export const channelStatusLabels: Record<ChannelRow["status"], string> = {
  UNCONFIGURED: "未配置", UNVERIFIED: "待测试", VERIFIED: "已验证", FAILED: "测试失败",
};
