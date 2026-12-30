import type {AutomataConfig} from './api';
import {expertVersion} from './ai/hardCheckpoints';
import {ChoiceButtons} from './DecisionControls';
import {t} from './messages';

// An empty request leaves the Hard assignment to the server, including on older deployments.
export type BotSetup = {policy?: 'expert'};

export function AutomatedOpponents({bots, onChange, humanCount, automata, disabled = false, pauseAfterPhase, onPauseAfterPhaseChange}: {
    bots: BotSetup[]; onChange: (bots: BotSetup[]) => void;
    humanCount: number; automata?: AutomataConfig; disabled?: boolean;
    pauseAfterPhase: boolean; onPauseAfterPhaseChange: (enabled: boolean) => void;
}) {
    const players = humanCount + bots.length;
    const version = bots.length > 0 && humanCount > 0 ? automata?.automataVersionsByPlayerCount?.[players] : undefined;
    const versionLabel = version ? t('bots.versionForPlayers', {count: players, version})
        : automata?.automataVersion && t('bots.updated', {version: automata.automataVersion});
    const canChoose = automata?.expertAutomataVersion === expertVersion;
    return <fieldset className="automated-opponents" disabled={disabled}>
        <legend>{t('bots.opponents')}</legend>
        <p className="muted small">
            {t(canChoose ? 'bots.choosePolicy' : 'bots.experimental')}
            {versionLabel && (!bots.length || bots.some(bot => !bot.policy)) && <span className="automated-versions"> {canChoose && `${t('bots.difficulty.HARD')} · `}{versionLabel}</span>}
            {bots.some(bot => bot.policy === 'expert') && <span className="automated-versions"> {t('bots.expert')} · {expertVersion}.</span>}
        </p>
        {bots.map((bot, index) => <div className="automated-seat" key={index}>
            <span>{t('bots.number', {number: index + 1})}</span>
            {canChoose && <ChoiceButtons<'hard' | 'expert'> label={t('bots.policy', {number: index + 1})}
                value={bot.policy ?? 'hard'} disabled={disabled}
                choices={[{value: 'hard', label: t('bots.difficulty.HARD')}, {value: 'expert', label: t('bots.expert')}]}
                onChange={policy => onChange(bots.map((seat, i) => i !== index ? seat : policy === 'expert' ? {policy} : {}))}/>}
            <button type="button" className="secondary" aria-label={t('bots.removeNumber', {number: index + 1})}
                onClick={() => onChange(bots.filter((_, i) => i !== index))}>{t('hosted.remove')}</button>
        </div>)}
        <button type="button" className="secondary" disabled={players >= 6 || bots.length >= 5}
            onClick={() => onChange([...bots, {}])}>{t('bots.add')}</button>
        {bots.length > 0 && <>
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
