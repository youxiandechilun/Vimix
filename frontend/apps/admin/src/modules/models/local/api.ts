import { api } from '@/api';
import { array, oneOf, shape, text } from '@/http/parse';

export interface LocalModel {
  id: 'local-whisper';
  displayName: string;
  kind: 'TRANSCRIPTION';
  source: 'LOCAL';
  engine: 'faster-whisper';
  execution: 'ON_DEMAND';
  status: 'NOT_PROBED';
  billing: 'NO_CREDIT';
  note: string;
}
export const parseLocalModel = shape<LocalModel>({
  id: oneOf('local-whisper'), displayName: text, kind: oneOf('TRANSCRIPTION'), source: oneOf('LOCAL'),
  engine: oneOf('faster-whisper'), execution: oneOf('ON_DEMAND'), status: oneOf('NOT_PROBED'),
  billing: oneOf('NO_CREDIT'), note: text,
});
export const parseLocalModels = array(parseLocalModel);
export const getLocalModels = (signal?: AbortSignal): Promise<LocalModel[]> =>
  api.get('/models/local', { signal, parse: parseLocalModels });
