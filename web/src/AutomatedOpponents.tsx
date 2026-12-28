import type {AutomataConfig} from './api';
import {t} from './messages';

export function AutomatedOpponents({count, onChange, humanCount, automata, disabled = false, pauseAfterPhase, onPauseAfterPhaseChange}: {
    count: number; onChange: (count: number) => void;
    humanCount: number; automata?: AutomataConfig; disabled?: boolean;
    pauseAfterPhase: boolean; onPauseAfterPhaseChange: (enabled: boolean) => void;
}) {
    const players = humanCount + count;
    const version = count > 0 && humanCount > 0 ? automata?.automataVersionsByPlayerCount?.[players] : undefined;
    const versionLabel = version ? t('bots.versionForPlayers', {count: players, version})
        : automata?.automataVersion && t('bots.updated', {version: automata.automataVersion});
    return <fieldset className="automated-opponents" disabled={disabled}>
        <legend>{t('bots.opponents')}</legend>
        <p className="muted small">{t('bots.experimental')}{versionLabel && <> {versionLabel}</>}</p>
        {Array.from({length: count}, (_, index) => <div className="automated-seat" key={index}>
            <span>{t('bots.number', {number: index + 1})}</span>
            <button type="button" className="secondary" aria-label={t('bots.removeNumber', {number: index + 1})}
                onClick={() => onChange(count - 1)}>{t('hosted.remove')}</button>
        </div>)}
        <button type="button" className="secondary" disabled={players >= 6}
            onClick={() => onChange(count + 1)}>{t('bots.add')}</button>
        {count > 0 && <>
            <label className="bot-phase-option">
                <input type="checkbox" checked={pauseAfterPhase}
                    onChange={event => onPauseAfterPhaseChange(event.target.checked)}/>
                {t('bots.pauseAfterPhase')}
            </label>
            <p className="muted small">{t('bots.hosting')}</p>
        </>}
        <p className="muted small">{t('bots.seatCount', {count: players})}</p>
    </fieldset>;
}
