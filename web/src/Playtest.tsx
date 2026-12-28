import {useEffect, useRef, useState} from 'react';
import {errorCode} from './api';
import type {PlaytestVersion, Snapshot} from './api';
import {CardInspectionDialog} from './CardInspectionDialog';
import {FinalScores} from './FullGamePanels';
import {t} from './messages';
import './playtest.css';

export type WithdrawPlaytest = (signal: AbortSignal) => Promise<void>;

/** Earlier participants can still withdraw while playing or after seeing their assignment. */
export function PlaytestOptions({withdraw, version}: {
    withdraw: WithdrawPlaytest; version?: PlaytestVersion | null;
}) {
    const pending = useRef<AbortController | null>(null);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');
    useEffect(() => () => pending.current?.abort(), []);

    async function leave() {
        if (pending.current) return;
        const controller = new AbortController();
        pending.current = controller;
        setBusy(true);
        setError('');
        try {
            await withdraw(controller.signal);
        } catch (failure) {
            if (controller.signal.aborted) return;
            setError(t(errorCode(failure) === 'OUTCOME_UNKNOWN' ? 'error.OUTCOME_UNKNOWN' : 'playtest.failed'));
        } finally {
            pending.current = null;
            if (!controller.signal.aborted) setBusy(false);
        }
    }

    return <section className={version ? 'playtest-results' : 'playtest-options'}
        data-html2canvas-ignore aria-busy={busy}>
        {version ? <h3>{t(`playtest.version.${version}`)}</h3> : <strong>{t('playtest.ended')}</strong>}
        <details className="playtest-withdraw">
            <summary>{t('playtest.leave')}</summary>
            <p>{t('playtest.leaveEffect')}</p>
            <button type="button" disabled={busy} className="secondary"
                onClick={() => void leave()}>{t('playtest.confirmLeave')}</button>
        </details>
        {busy && <p role="status">{t('hosted.working')}</p>}
        {error && <p role="alert" className="error">{error}</p>}
    </section>;
}

export function GameResults({snapshot, withdraw, onFeedback}: {
    snapshot: Snapshot; withdraw?: WithdrawPlaytest; onFeedback?: () => void;
}) {
    const [open, setOpen] = useState(true);
    const finished = snapshot.game.stage === 'FINISHED';
    const title = t(finished ? 'game.finalScores' : 'playtest.title');
    const close = () => setOpen(false);
    const showResults = finished || !!withdraw;
    const feedback = onFeedback && <button type="button" className="secondary automata-feedback" aria-haspopup="dialog"
        onClick={() => {close(); onFeedback();}}>{t('feedback.automata')}</button>;
    return <>
        <div className="result-controls" data-html2canvas-ignore={finished ? undefined : true}>
            {showResults && <button type="button" className="secondary final-scores-toggle" aria-haspopup="dialog"
                onClick={() => setOpen(true)}>{title}</button>}
            {feedback}
        </div>
        {showResults && open && <CardInspectionDialog label={title} close={close} className="final-scores-dialog">
            <button type="button" className="close-detail" aria-label={t('table.close')} onClick={close}>×</button>
            {finished ? <FinalScores snapshot={snapshot}/> : <h2 data-html2canvas-ignore>{title}</h2>}
            {feedback}
            {withdraw && <PlaytestOptions withdraw={withdraw} version={snapshot.playtest?.version}/>}
        </CardInspectionDialog>}
    </>;
}
