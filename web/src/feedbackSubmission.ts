import {request} from './api';

export const difficultyRatings = [1, 2, 3, 4, 5] as const;
export type DifficultyRating = typeof difficultyRatings[number];

export interface FeedbackSubmission {
    operationId: string;
    revision: number;
    message: string;
    /** Perceived difficulty from very easy to very hard, independent of the saved bot policy. */
    automataDifficulty?: DifficultyRating;
    /** Base64 PNG containing only the selected pixels. */
    imagePng?: string;
}

export type SendPlayerFeedback = (submission: FeedbackSubmission, signal: AbortSignal) => Promise<void>;

export async function sendPlayerFeedback(gamePath: string, token: string | undefined,
    submission: FeedbackSubmission, signal: AbortSignal) {
    await request<{id: string}>(`${gamePath}/feedback`, token, submission, signal);
}
