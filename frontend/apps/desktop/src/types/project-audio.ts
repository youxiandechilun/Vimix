import type { ModelOption, MicroString } from "./api";

export type AudioTrackKind = "VOICE" | "MUSIC" | "SFX";
export interface AudioTrackInput {
  id: string; kind: AudioTrackKind; assetId: number | null; candidateId: number | null; label: string;
  sourceStartMs: number; sourceEndMs: number; projectStartMs: number; projectEndMs: number;
  volume: number; loop: boolean; fadeInMs: number; fadeOutMs: number; muted: boolean; subtitles: boolean;
}
export interface AudioTrack extends AudioTrackInput { url: string; durationMs: number; unavailable: boolean }
export interface ProjectAudio { revision: number; originalVolume: number; tracks: AudioTrack[] }
export interface AudioSuggestion {
  durationMs: number; bpm: number | null; beatsMs: number[]; energy: { atMs: number; rms: number }[];
  suggestedTrack: AudioTrackInput; transcriptSegments: { startMs: number; endMs: number; text: string }[]; note: string;
}
export interface SpeechOptions { models: ModelOption[]; voices: string[]; maxCharacters: number }
export interface SpeechRequest { modelId: number; text: string; voice: string; speed: number }
export interface SpeechQuote {
  modelId: number; displayName: string; priceVersionId: number; unitPriceMicro: MicroString;
  maxMicro: MicroString; characters: number; fingerprint: string;
}
