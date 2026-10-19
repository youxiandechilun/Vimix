export interface HostHealth {
  status: string;
  sdkVersion: string;
  activeUnits: number;
  devSimulator: boolean;
  credentials: { name: string; configured: boolean }[];
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

export function parseHostHealth(value: unknown): HostHealth {
  if (!isRecord(value) || typeof value.status !== "string" || typeof value.sdkVersion !== "string"
    || typeof value.activeUnits !== "number" || !Number.isSafeInteger(value.activeUnits) || value.activeUnits < 0
    || typeof value.devSimulator !== "boolean" || !isRecord(value.credentials)) {
    throw new Error("宿主返回的健康信息格式不正确，请检查宿主版本");
  }
  const credentials = Object.entries(value.credentials).map(([name, configured]) => {
    if (typeof configured !== "boolean") throw new Error("宿主返回的凭据状态格式不正确");
    return { name, configured };
  });
  return { status: value.status, sdkVersion: value.sdkVersion, activeUnits: value.activeUnits, devSimulator: value.devSimulator, credentials };
}
