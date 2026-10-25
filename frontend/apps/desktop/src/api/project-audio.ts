import { http } from "./http";
import type { TaskRow } from "@/types/content";
import type { AudioSuggestion, AudioTrackInput, AudioTrackKind, ProjectAudio, SpeechOptions, SpeechQuote, SpeechRequest } from "@/types/project-audio";

export const projectAudioApi = {
  get: (id: number) => http.get<ProjectAudio>(`/api/v1/projects/${id}/audio`),
  save: (id: number, body: { revision: number; originalVolume: number; tracks: AudioTrackInput[] }) => http.put<ProjectAudio>(`/api/v1/projects/${id}/audio`, body),
  analyze: (id: number, body: { assetId?: number; candidateId?: number; kind: AudioTrackKind }) => http.post<AudioSuggestion>(`/api/v1/projects/${id}/audio/analyze`, body),
  speechOptions: (id: number) => http.get<SpeechOptions>(`/api/v1/projects/${id}/speech/options`),
  speechQuote: (id: number, body: SpeechRequest) => http.post<SpeechQuote>(`/api/v1/projects/${id}/speech/quote`, body),
  speech: (id: number, body: SpeechRequest & { quote: SpeechQuote; idempotencyKey: string }) => http.post<TaskRow>(`/api/v1/projects/${id}/speech`, body),
};
