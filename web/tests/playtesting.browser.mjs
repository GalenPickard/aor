import assert from 'node:assert/strict';
import {join} from 'node:path';
import {open} from './browser-support.mjs';
import {checkFinished} from './table.browser.mjs';

const web = process.env.MAP_WEB_URL;
const page = await open('about:blank');
const click = selector => page.evaluate(`document.querySelector('${selector}').click()`);
const capture = name => page.viewportScreenshot(join(process.env.AOR_BROWSER_ARTIFACTS, name + '.png'));

function observeLocalRequests() {
    const send = window.fetch.bind(window);
    window.playtestRequests = [];
    window.botCommands = [];
    window.fetch = (input, options) => {
        const path = String(input);
        if (path.includes('/playtest')) window.playtestRequests.push(path);
        if (path === '/api/games' && options?.method === 'POST') window.creation = JSON.parse(options.body);
        if (path.endsWith('/bots/commands')) window.botCommands.push(JSON.parse(options.body));
        return send(input, options);
    };
}

async function viewport(mobile) {
    await page.send('Emulation.setDeviceMetricsOverride', {
        width: mobile ? 390 : 1440, height: mobile ? 844 : 980, deviceScaleFactor: 1, mobile,
    });
}

async function reachable(label) {
    assert(await page.call(async label => {
        const target = [...document.querySelectorAll('button')].find(node => node.textContent === label);
        if (!target || target.disabled) return false;
        target.scrollIntoView({block: 'center'});
        await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
        const box = target.getBoundingClientRect();
        return document.documentElement.scrollWidth <= innerWidth + 1 &&
            target.contains(document.elementFromPoint(box.x + box.width / 2, box.y + box.height / 2));
    }, label), `Reachable ${label} without horizontal scrolling`);
}

async function createSolo(count, screenshot, version) {
    await page.fill('#game-name', 'Solo game');
    for (let i = 1; i < count; i++) await page.click('Add automated opponent');
    await reachable('Create game');
    assert.equal(await page.evaluate(`document.querySelector('[name=playtest], .playtest-consent')`), null);
    assert.doesNotMatch(await page.evaluate('document.body.innerText'), /Help improve the automata/i);
    if (version) {
        const description = await page.evaluate(`document.querySelector('.automated-opponents').textContent`);
        assert(description.includes(`Version for ${count} players: ${version}.`));
    }
    await capture(screenshot);
    await page.click('Create game');
}

function checkCreation(body, count) {
    assert.equal(body.players.length, 1);
    assert.deepEqual(body.bots, Array.from({length: count - 1}, () => ({})));
    assert.equal('playtest' in body, false);
}

async function checkLocalCreation(count, version) {
    await page.send('Page.navigate', {url: web + '/play'});
    await page.wait(`document.querySelector('#names')`, 'local creation');
    await page.fill('#names', 'Ada');
    await createSolo(count, `solo-${count}-desktop`, version);
    await page.wait(`document.querySelectorAll('.seat-links a').length === 1`, 'only the human gets a link');
    checkCreation(await page.evaluate('window.creation'), count);
    assert.deepEqual(await page.evaluate('window.playtestRequests'), []);
    const url = await page.evaluate(`document.querySelector('.seat-links a').href`);
    await page.send('Page.navigate', {url});
    await page.wait(`document.querySelector('#bid') && document.querySelectorAll('.player-status').length === ${count - 1}`,
        'real workers have bid');
    const state = await page.snapshot();
    assert.equal(state.playtest ?? null, null);
    assert.deepEqual(state.automation.players.map(bot => bot.policyVersion), Array(count - 1).fill(version));
    const commands = await page.evaluate('window.botCommands');
    assert.deepEqual(new Set(commands.map(command => command.seat)), new Set(state.submitted));
    assert(commands.every(command => !('thinkMillis' in command)));
    assert.deepEqual(await page.evaluate('window.playtestRequests'), []);
    return state;
}

async function checkAutomataFeedback(opening) {
    await page.fill('#bid', '7');
    await page.evaluate(`window.ratings = [];
        const submit = window.fetch.bind(window);
        window.fetch = async (input, options) => {
            if (!String(input).endsWith('/feedback')) return submit(input, options);
            window.ratings.push(JSON.parse(options.body));
            if (window.ratings.length === 1) {
                return Response.json({code: 'INVALID_AUTOMATA_RATING'}, {status: 400});
            }
            const response = await submit(input, options);
            if (response.ok && window.ratings.length === 2) throw new Error('Lost reply');
            return response;
        }; true`);
    await click('.feedback-entry');
    const submit = '.feedback-footer button[type=submit]';
    assert.equal(await page.evaluate(`document.querySelectorAll('.automata-rating input').length`), 5);
    assert(await page.evaluate(`document.querySelector('${submit}').disabled`));
    await click('.automata-rating input[value="2"]');
    await reachable('Send');
    await page.click('Clear rating');
    assert(await page.evaluate(`document.querySelector('${submit}').disabled`));
    await click('.automata-rating input[value="4"]');
    await page.fill('#feedback-message', 'Venice bid too much for turn order.');
    await capture('automata-rating-desktop');
    await page.click('Send');
    await page.wait(`document.querySelector('.feedback-dialog [role=alert]')`, 'rating rejection');
    assert.equal(await page.evaluate(`document.querySelector('#feedback-message').value`), 'Venice bid too much for turn order.');
    assert.equal(await page.evaluate(`document.querySelector('.automata-rating input:checked').value`), '4');
    await click('.automata-rating input[value="3"]');
    await page.click('Send');
    await page.wait(`document.querySelector('.feedback-dialog [role=alert]')?.textContent.includes('Delivery')`, 'lost rating receipt');
    assert(await page.evaluate(`document.querySelector('.automata-rating').disabled`));
    await page.click('Retry send');
    await page.wait(`document.querySelector('.feedback-receipt')`, 'rating received');
    const requests = await page.evaluate('window.ratings');
    assert.equal(requests.length, 3);
    assert.deepEqual(requests[1], requests[2]);
    assert.deepEqual(requests[1], {operationId: requests[1].operationId, revision: opening.revision,
        automataDifficulty: 3, message: 'Venice bid too much for turn order.'});
    assert.equal(await page.evaluate(`document.querySelector('#bid').value`), '7');
    assert.equal((await page.snapshot()).revision, opening.revision);
    assert.deepEqual(await page.evaluate('window.playtestRequests'), []);
}

async function checkRegisteredCreation() {
    await page.send('Page.navigate', {url: web + '/tests/portal-harness.html'});
    await page.wait(`document.querySelector('.create-registered > summary')`, 'registered creator');
    await click('.create-registered > summary');
    await createSolo(4, 'solo-registered-phone');
    await page.wait(`document.querySelector('.create-registered [role=alert]')`, 'fixture rejects creation');
    const requests = await page.evaluate('window.portalRequests');
    assert.deepEqual(requests.filter(request => request.path.includes('/playtest')), []);
    checkCreation(requests.find(request => request.path === '/api/games').body, 4);
    assert.equal(await page.evaluate(`document.querySelectorAll('.automated-seat').length`), 3,
        'A rejected creation preserves the selected opponents');
}

// The retired comparison cannot create fixtures. Model its private participant view and withdrawal
// reply while using a live opening bid and the application's ordinary polling and draft handling.
function loadParticipant(snapshot) {
    const send = window.fetch.bind(window);
    window.withdrawals = 0;
    window.fetch = async (input, init) => {
        if (input !== `/api/games/${snapshot.gameId}/playtest/withdraw` || init?.method !== 'POST') {
            return send(input, init);
        }
        if (++window.withdrawals === 1) return Response.json({code: 'STORAGE_UNAVAILABLE'}, {status: 503});
        window.setUiSnapshot({...snapshot, playtest: null});
        return Response.json({withdrawn: true});
    };
    window.setUiSnapshot(snapshot);
}

async function checkLegacyWithdrawal(opening) {
    await page.send('Page.navigate', {url: web + '/tests/ui-harness.html'});
    await page.wait(`typeof window.setUiSnapshot === 'function'`, 'participant harness');
    await page.call(loadParticipant, {
        ...opening, playtest: {version: null},
        automation: {...opening.automation, paused: true,
            players: opening.automation.players.map(bot => ({...bot, policyVersion: 'hard'}))},
    });
    await page.wait(`document.querySelector('#bid')`, 'opening bid');
    await page.fill('#bid', '7');
    await click('#tool-configuration');
    await click('.playtest-withdraw summary');
    await reachable('Confirm withdrawal');
    assert.doesNotMatch(await page.evaluate('document.body.innerText'), /You played against|aor-hard-/);
    await capture('legacy-withdraw-desktop');
    await page.click('Confirm withdrawal');
    await page.wait(`document.querySelector('.playtest-options [role=alert]')`, 'withdrawal error');
    const reads = await page.evaluate('window.uiRequests');
    await page.wait(`window.uiRequests > ${reads}`, 'participant poll after rejection');
    assert.equal(await page.evaluate(`document.querySelector('#bid').value`), '7');
    await page.click('Confirm withdrawal');
    await page.wait(`window.withdrawals === 2 && !document.querySelector('.playtest-options')`,
        'withdrawal is reflected in the active game');
    assert.equal(await page.evaluate(`document.querySelector('#bid').value`), '7');
}

async function checkLegacyResults(opening) {
    await checkFinished(page, web, {...opening, playtest: {version: 'IMPROVED'}});
    await click('.final-scores-toggle');
    await page.wait(`document.querySelector('dialog[open] .playtest-results h3')`, 'assignment with final scores');
    assert.match(await page.evaluate(`document.querySelector('.playtest-results h3').textContent`),
        /You played against Hard with the December 19 purchase policy/);
    assert.equal(await page.evaluate(`document.querySelector('.playtest-results form, .playtest-results textarea')`), null);
    assert.doesNotMatch(await page.evaluate('document.body.innerText'), /Play the other version/);
    await click('.playtest-withdraw summary');
    await reachable('Confirm withdrawal');
    await capture('legacy-results-phone');
    await click('.final-scores-dialog .automata-feedback');
    await page.wait(`document.querySelector('.feedback-dialog[open] .automata-rating')`, 'feedback from final scores');
    assert.equal(await page.evaluate(`document.querySelectorAll('dialog[open]').length`), 1);
    await click('.automata-rating input[value="1"]');
    const reads = await page.evaluate('window.uiRequests');
    await page.wait(`window.uiRequests > ${reads}`, 'poll during rating');
    assert.equal(await page.evaluate(`document.querySelector('.automata-rating input:checked').value`), '1');
    await reachable('Send');
    await capture('automata-rating-phone');
    await page.fill('#feedback-message', 'I could corner the silk market.');
    await page.send('Input.dispatchKeyEvent', {type: 'keyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27});
    await page.wait(`!document.querySelector('.feedback-dialog')`, 'dismiss rating to inspect the game');
    await click('.result-controls .automata-feedback');
    await page.wait(`document.querySelector('.automata-rating input:checked')?.value === '1'`, 'rating is retained');
    assert.equal(await page.evaluate(`document.querySelector('#feedback-message').value`), 'I could corner the silk market.');
    await page.click('Cancel');
    await page.wait(`!document.querySelector('.feedback-dialog')`, 'cancel returns to table');
    assert.deepEqual(await page.evaluate('window.uiCommands'), []);
    await capture('automata-table-phone');
}

try {
    await page.send('Page.enable');
    await page.send('Page.addScriptToEvaluateOnNewDocument', {source: `(${observeLocalRequests})();`});
    await viewport(false);
    const opening = await checkLocalCreation(3, 'aor-hard-2026-12-26-1');
    await checkAutomataFeedback(opening);
    await checkLocalCreation(4, 'aor-hard-2026-12-23-1');
    await checkLegacyWithdrawal(opening);
    await viewport(true);
    await checkRegisteredCreation();
    await checkLegacyResults(opening);
    console.log('Passed: qualified solo opponents, retired enrollment, legacy withdrawal and assignment.');
} finally {
    page.ws.close();
    await fetch(`${process.env.MAP_CDP_URL}/json/close/${page.target.id}`);
}
