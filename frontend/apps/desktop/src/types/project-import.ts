export interface ProjectImportHistory {
  sourceProjectId: number;
  sourceUserId: number;
  importedAt: string;
  tasks: {
    id: number;
    taskType: string;
    status: string;
    progressDone: number | null;
    progressTotal: number | null;
    errorMessage: string | null;
    createdAt: string;
    qualityReviews: { stepId: number; state: string; summary: string | null;
      checks: { name: string; result: string; detail: string }[] }[];
    candidates: { sourceCandidateId: number; assetId: number | null; workId: number | null; kind: string;
      title: string; status: string; url: string | null; unavailableReason: string | null }[];
  }[];
}
