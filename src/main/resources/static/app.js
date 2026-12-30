'use strict';

/*
 * Texts from the server are only ever inserted with textContent, never as HTML. The SCIM token lives in
 * the variable below and nowhere else, so it is gone when the page is reloaded.
 */
let secretToken = null;
let secretVisible = false;

let auth = { authenticated: false, expiresAt: null, scopes: [] };
let run = null;
let guide = null;         // the latest manual instructions
let action = null;        // the button action in progress, so nothing is started twice
let pollTimer = null;
let nextAuthCheck = 0;    // so an expiring sign-in is not checked every second
let shownFailure = null;  // the failed run for which the fallback was already opened

const POLL_MS = 1000;
const POLL_AFTER_ERROR_MS = 3000;
const AUTH_CHECK_MS = 10000;

const $ = id => document.getElementById(id);

// ---- small helpers ----

function el(tag, className, ...content) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  node.append(...content.filter(part => part !== null && part !== undefined).map(part => part instanceof Node ? part : String(part)));
  return node;
}

function button(label, onClick) {
  const node = el('button', 'small', label);
  node.type = 'button';
  node.addEventListener('click', onClick);
  return node;
}

function details(pairs) {
  const list = el('dl');
  for (const [name, value, className] of pairs) {
    if (value === null || value === undefined || value === '') continue;
    list.append(el('dt', '', name), el('dd', className, value));
  }
  return list;
}

function notice(kind, ...content) {
  return el('div', 'notice ' + kind, ...content);
}

const time = iso => iso ? new Date(iso).toLocaleTimeString() : '';
const plural = (count, word) => count + ' ' + word + (count === 1 ? '' : 's');

async function copy(text, source) {
  const label = source.textContent;
  try {
    await navigator.clipboard.writeText(text);
    source.textContent = 'Copied';
  } catch {
    source.textContent = 'Copy failed';
  }
  setTimeout(() => { source.textContent = label; }, 1500);
}

class ApiError extends Error {
  constructor(status, body) {
    super((body && (body.message || body.error)) || 'The server answered with HTTP ' + status + '.');
    this.status = status;
    this.body = body || {};
  }
}

/** @returns the JSON answer, or null if there is none */
async function api(method, path, body) {
  // The server only accepts changes with this header, because other pages cannot send it (BrowserSecurityFilter).
  const options = { method, cache: 'no-store', headers: { Accept: 'application/json', 'X-Requested-With': 'fetch' } };
  if (body) {
    options.headers['Content-Type'] = 'application/json';
    options.body = JSON.stringify(body);
  }
  let response;
  try {
    response = await fetch(path, options);
  } catch {
    throw new ApiError(0, { message: 'The app cannot be reached. Is it still running?' });
  }
  let json = null;
  try {
    json = await response.json();
  } catch {
    // no JSON, for example 204
  }
  if (response.ok) return json;
  if (response.status === 401) await loadAuth(); // the sign-in may have expired meanwhile
  throw new ApiError(response.status, json);
}

function errorNotice(error) {
  const graph = error.body ? error.body.graph : null;
  const box = notice('error', error.message);
  if (graph) {
    box.append(details([
      ['HTTP status', graph.httpStatus],
      ['Graph error code', graph.errorCode, 'mono'],
      ['request-id', graph.requestId, 'mono'],
      ['Category', error.body.category],
      ['Operation', error.body.operation]]));
  }
  return box;
}

/** Runs one button action at a time and shows its problem in the given place. */
async function perform(name, messageId, work) {
  if (action) return;
  action = name;
  renderButtons();
  $(messageId).replaceChildren();
  try {
    await work();
  } catch (error) {
    $(messageId).replaceChildren(errorNotice(error));
  } finally {
    action = null;
    renderButtons();
  }
}

// ---- 1. sign-in ----

async function loadAuth() {
  try {
    const response = await fetch('/auth/status', { cache: 'no-store' });
    auth = await response.json();
  } catch {
    auth = { authenticated: false, expiresAt: null, scopes: [] };
  }
  renderAuth();
  renderButtons();
}

function renderAuth() {
  $('auth-badge').textContent = auth.authenticated ? 'Signed in' : 'Signed out';
  $('auth-badge').className = 'badge ' + (auth.authenticated ? 'good' : 'neutral');
  $('sign-in').hidden = auth.authenticated;
  $('sign-out').hidden = !auth.authenticated;
  $('auth-scopes').hidden = !auth.authenticated;
  $('auth-scopes-title').textContent = plural(auth.scopes.length, 'permission');
  $('auth-scope-list').replaceChildren(...auth.scopes.map(scope =>
      el('li', '', scope.replace('https://graph.microsoft.com/', ''))));
  renderExpiry();
}

function renderExpiry() {
  if (!auth.authenticated) {
    $('auth-expiry').textContent = 'Sign in as an administrator to start';
    return;
  }
  const seconds = Math.max(0, Math.floor((Date.parse(auth.expiresAt) - Date.now()) / 1000));
  $('auth-expiry').textContent = 'Sign-in expires in ' + Math.floor(seconds / 60) + ':'
      + String(seconds % 60).padStart(2, '0') + ' (' + time(auth.expiresAt) + ')';
}

async function signOut() {
  await perform('sign-out', 'run-message', async () => {
    await api('POST', '/auth/logout');
    location.replace('/'); // also forgets the token and everything shown
  });
}

/** The text comes from the address, so anyone could have written it. It is shown as plain, short text. */
function showAuthError() {
  const message = new URLSearchParams(location.search).get('authError');
  if (!message) return;
  $('banner-text').textContent = 'Sign-in failed: ' + message.slice(0, 300);
  $('banner').hidden = false;
  history.replaceState(null, '', location.pathname);
}

// ---- 2. setup ----

const STATUS_CLASS = {
  PENDING: 'neutral', RUNNING: 'running', SUCCEEDED: 'good', FAILED: 'bad', SKIPPED: 'neutral',
  PARTIAL_FAILURE: 'warn'
};

const isActive = () => run !== null && run.overallStatus === 'RUNNING';
const hasFailed = () => run !== null && ['FAILED', 'PARTIAL_FAILURE'].includes(run.overallStatus);

async function loadLatestRun() {
  showRun(await api('GET', '/api/entra/setup/latest'));
}

function startSetup() {
  return perform('run', 'run-message', async () => {
    let started;
    try {
      started = await api('POST', '/api/entra/setup/run');
    } catch (error) {
      if (error.status === 409) await loadLatestRun(); // started elsewhere: show that run
      throw error;
    }
    setSecret(started.oneTimeScimSecretToken);
    $('cleanup-result').replaceChildren();
    $('fallback-message').replaceChildren();
    $('run-message').replaceChildren(notice('', started.tokenDisplayWarning
        + ' You find the SCIM token under "Manual fallback and SCIM secret" until you reload this page.'));
    showRun(started.run);
  });
}

function showRun(state) {
  run = state;
  guide = state.manualFallback;
  renderRun();
  renderResources();
  renderGuide();
  renderButtons();
  if (hasFailed() && shownFailure !== run.runId) {
    shownFailure = run.runId;
    $('fallback').open = true;
  }
  $('fallback').classList.toggle('attention', hasFailed());
  clearTimeout(pollTimer);
  if (isActive()) pollTimer = setTimeout(poll, POLL_MS);
}

async function poll() {
  const id = run.runId;
  try {
    const state = await api('GET', '/api/entra/setup/runs/' + encodeURIComponent(id));
    showRun(state);
    if (!isActive()) loadProof();
  } catch (error) {
    $('run-message').replaceChildren(errorNotice(error));
    if (error.status === 0 || error.status >= 500) {
      pollTimer = setTimeout(poll, POLL_AFTER_ERROR_MS);
    } else { // signed out, or the app was restarted and has forgotten the run
      run = null;
      guide = null;
      $('fallback').classList.remove('attention');
      renderRun();
      renderResources();
      renderGuide();
      renderButtons();
    }
  }
}

function renderRun() {
  const status = run && run.overallStatus;
  $('run-badge').textContent = status ? status.replace('_', ' ') : 'Not run yet';
  $('run-badge').className = 'badge ' + (STATUS_CLASS[status] || 'neutral');
  let info = 'Creates or reuses the app, the group and the provisioning job';
  if (run && run.startedAt) {
    info = 'Started ' + time(run.startedAt);
    if (run.finishedAt) {
      const seconds = (Date.parse(run.finishedAt) - Date.parse(run.startedAt)) / 1000;
      info += ', finished after ' + seconds.toFixed(1) + ' s';
    }
  }
  $('run-info').textContent = info;
  $('run').textContent = hasFailed() ? 'Resume / Retry Setup' : 'Run One-Click SCIM Setup';
  $('steps').replaceChildren(...(run ? run.steps.map(renderStep) : []));
}

function renderStep(step, index) {
  const head = el('div', 'step-head',
      el('span', 'step-title', (index + 1) + '. ' + step.label));
  if (step.attempts !== null) {
    head.append(el('span', 'muted', step.status === 'FAILED'
        ? 'gave up after ' + plural(step.attempts, 'attempt')
        : 'ready after ' + plural(step.attempts, 'attempt')));
  }
  if (step.reused !== null) {
    head.append(el('span', 'tag ' + (step.reused ? 'reused' : 'info'), step.reused ? 'Reused' : 'Created'));
  }
  head.append(el('span', 'badge ' + STATUS_CLASS[step.status], step.status));

  const item = el('li', 'step is-' + step.status.toLowerCase(), head);
  if (step.summary) item.append(el('p', 'step-text', step.summary));
  if (step.warning) item.append(notice('warning', step.warning));
  if (step.diagnostic) item.append(renderDiagnostic(step.diagnostic));
  return item;
}

function renderDiagnostic(diagnostic) {
  const box = el('details', '', el('summary', '', 'Diagnostic details'), details([
    ['HTTP status', diagnostic.httpStatus],
    ['Graph error code', diagnostic.graphErrorCode, 'mono'],
    ['Setup error code', diagnostic.errorCode, 'mono'],
    ['request-id', diagnostic.requestId, 'mono'],
    ['client-request-id', diagnostic.clientRequestId, 'mono'],
    ['Operation', diagnostic.operation],
    ['Category', diagnostic.category],
    ['Retryable', diagnostic.retryable ? 'Yes, running it again may be enough' : 'No, something has to be fixed first']]));
  box.open = true;
  return el('div', '', notice('error', diagnostic.message), box);
}

// ---- 3. resources and cleanup ----

function renderResources() {
  const found = run ? run.resources : null;
  if (!found || !found.servicePrincipalId) {
    $('resources').replaceChildren(el('p', 'muted', 'Nothing confirmed yet. Run the setup to see what exists.'));
    return;
  }
  $('resources').replaceChildren(details([
    ['Enterprise app', found.appDisplayName],
    ['Service principal ID', found.servicePrincipalId, 'mono'],
    ['Application object ID', found.applicationObjectId, 'mono'],
    ['Group', found.groupDisplayName],
    ['Group ID', found.groupId, 'mono'],
    ['Group type', { DYNAMIC: 'Dynamic: members are added by a rule', ASSIGNED: 'Assigned: add members by hand' }[found.groupType]],
    ['App role', found.selectedRoleName],
    ['Provisioning job', found.jobId, 'mono'],
    ['Job state', found.jobId ? renderJobState(found.jobRunning) : null]]));
}

/** Every run creates a new token. If the run then fails, a job from before may not know it yet. */
function renderJobState(running) {
  if (!running) return el('span', 'badge neutral', 'NOT STARTED');
  if (!hasFailed()) return el('span', 'badge good', 'ACTIVE');
  return el('span', '', el('span', 'badge warn', 'ACTIVE'),
      ' It may still use the previous token, which no longer works. Retry the setup.');
}

const OUTCOME_CLASS = { DELETED: 'good', ALREADY_GONE: 'neutral', SKIPPED: 'warn', FAILED: 'bad' };

function cleanUp() {
  if (!window.confirm('Delete the enterprise app adrian-scim-app and the group adrian-scim-group from the tenant?\n\n'
      + 'Provisioning stops. Test users and all other objects stay.')) return undefined;
  return perform('cleanup', 'cleanup-result', async () => {
    const summary = await api('DELETE', '/api/entra/cleanup');
    const items = summary.items.map(item => el('li', 'step',
        el('div', 'step-head', el('span', 'step-title', item.type + ' ' + (item.displayName || '')),
            el('span', 'badge ' + OUTCOME_CLASS[item.outcome], item.outcome.replace('_', ' '))),
        el('p', 'step-text mono', item.id), item.detail ? el('p', 'step-text', item.detail) : null));
    const text = !summary.complete ? 'Some objects could not be deleted.'
        : items.length === 0 ? 'There was nothing to clean up.' : 'Cleanup finished.';
    $('run-message').replaceChildren();
    $('cleanup-result').replaceChildren(notice(summary.complete ? 'success' : 'error', text), el('ul', 'steps', ...items));
    await loadLatestRun();
  });
}

// ---- 4. manual fallback and token ----

function setSecret(token) {
  secretToken = token;
  secretVisible = false;
  renderSecret();
}

function renderSecret() {
  if (!secretToken) {
    $('secret').replaceChildren(el('p', 'muted',
        'No SCIM token in this page. It is shown only when it is created, by a setup run or with the button below.'));
    return;
  }
  const copyButton = button('Copy', () => copy(secretToken, copyButton));
  $('secret').replaceChildren(
      el('div', 'secret-row',
          el('span', 'secret-value mono', secretVisible ? secretToken : '••••••••'),
          button(secretVisible ? 'Hide' : 'Reveal', () => {
            secretVisible = !secretVisible;
            renderSecret();
          }),
          copyButton),
      el('p', 'step-text', 'Shown once: this SCIM token is only in the memory of this page and is gone after a reload.'));
}

function renderGuide() {
  if (!guide) {
    $('guide').replaceChildren(el('p', 'muted', isActive()
        ? 'If a step fails, the remaining manual steps appear here.'
        : 'No manual steps are needed right now. A fresh token also shows the instructions for the Entra portal.'));
    return;
  }
  const url = guide.scimEndpointUrl;
  const copyButton = button('Copy', () => copy(url, copyButton));
  const parts = [
    details([
      ['SCIM endpoint (Tenant URL)', el('span', 'secret-row', el('span', 'mono', url), copyButton)],
      ['Token fingerprint', guide.tokenFingerprint, 'mono']]),
    el('p', 'step-text', guide.tokenNote)];
  if (guide.alreadyCompletedSteps.length > 0) {
    parts.push(el('h3', '', 'Already done'),
        el('ul', '', ...guide.alreadyCompletedSteps.map(text => el('li', 'good', text))));
  }
  parts.push(el('h3', '', 'Remaining steps in the Entra portal'),
      el('ol', '', ...guide.remainingManualSteps.map(text => el('li', '', text))));
  $('guide').replaceChildren(...parts);
}

function createFallbackToken() {
  if (!window.confirm('Create a new SCIM token?\n\nThe current one stops working at once. Entra cannot send users until '
      + 'you enter the new one there or run the setup again.')) return undefined;
  return perform('new-token', 'fallback-message', async () => {
    const answer = await api('POST', '/api/entra/setup/fallback-token');
    setSecret(answer.oneTimeScimSecretToken);
    $('fallback-message').replaceChildren(notice('warning', answer.tokenDisplayWarning));
    guide = answer.manualFallback;
    renderGuide();
  });
}

// ---- 5. proof ----

const OPERATION_CLASS = {
  PROBE: 'neutral', READ: 'neutral', CREATE: 'good', UPDATE: 'info', DEACTIVATE: 'warn', DELETE: 'warn',
  AUTH_FAILED: 'bad'
};

let events = [];

async function loadProof() {
  try {
    await fetchProof();
  } catch (error) {
    $('provision-result').replaceChildren(errorNotice(error));
  }
}

async function fetchProof() {
  const [users, latestEvents] = await Promise.all([api('GET', '/api/scim/users'), api('GET', '/api/scim/events')]);
  events = latestEvents;
  $('users-count').textContent = '(' + users.length + ')';
  $('events-count').textContent = '(' + events.length + ')';
  fillTable('users', 5, 'Entra has not sent any users yet.', users.map(user => [
    el('td', '', user.userName),
    el('td', '', user.displayName),
    el('td', '', activeBadge(user.active)),
    el('td', 'time', time(user.updatedAt)),
    el('td', 'mono', user.id)]));
  fillTable('events', 5, 'No SCIM requests yet.', [...events].reverse().map(event => [
    el('td', 'time', time(event.timestamp)),
    el('td', '', el('span', 'badge ' + (OPERATION_CLASS[event.operation] || 'neutral'), event.operation)),
    el('td', 'mono', event.userName),
    el('td', '', activeBadge(event.active)),
    el('td', isNotFound(event) ? 'muted' : event.httpStatus < 400 ? 'good' : 'bad', event.httpStatus)]));
}

function activeBadge(active) {
  if (active === null) return '–';
  return el('span', 'badge ' + (active ? 'good' : 'warn'), active ? 'ACTIVE' : 'INACTIVE');
}

function fillTable(id, columns, emptyText, rows) {
  if (rows.length === 0) {
    const cell = el('td', 'empty', emptyText);
    cell.colSpan = columns;
    rows = [[cell]];
  }
  $(id).replaceChildren(...rows.map(cells => el('tr', '', ...cells)));
}

function provisionOnDemand(submit) {
  submit.preventDefault();
  return perform('provision', 'provision-result', async () => {
    await fetchProof();
    const newestBefore = events.length > 0 ? Date.parse(events[events.length - 1].timestamp) : 0;
    $('provision-result').replaceChildren(notice('', 'Entra is sending the user. This can take up to 30 seconds…'));
    const answer = await api('POST', '/api/entra/steps/provision-on-demand', { userObjectId: $('user-id').value.trim() });
    await fetchProof();
    showProvisionResult(answer, events.filter(event => Date.parse(event.timestamp) > newestBefore));
  });
}

const ARRIVED = {
  CREATE: 'was created in our app.', UPDATE: 'was updated in our app.', DEACTIVATE: 'was deactivated in our app.',
  DELETE: 'was deleted from our app.', READ: 'is already in our app, and nothing had to change.'
};

/** Entra looked for a user we do not have. That is an answer, not a problem. */
const isNotFound = event => event.operation === 'READ' && event.httpStatus === 404;

/** What our receiver got is the proof, because Entra's own answer can lack a result (docs/ai-mistakes-log.md). */
function describeReceived(received) {
  if (received.length === 0) return ['warning', 'Our app got no request from Entra.'];
  if (received.some(event => event.operation === 'AUTH_FAILED')) {
    return ['error', 'Our app refused Entra, because Entra sent an old or wrong SCIM token. '
        + 'Run the setup again: it gives Entra a new token.'];
  }
  // The last change counts. Before it, a 404 is normal: after a restart, Entra asks for a user we have forgotten.
  const last = received.findLast(event => event.operation !== 'PROBE' && event.operation !== 'READ')
      || received.findLast(event => event.httpStatus >= 400 && !isNotFound(event))
      || received.findLast(event => event.operation === 'READ' && !isNotFound(event));
  if (last && last.httpStatus >= 400) {
    return ['error', 'Our app could not do what Entra asked for: ' + last.operation + ', HTTP ' + last.httpStatus + '.'];
  }
  if (!last) return ['warning', 'Entra searched for the user in our app, but did not create them.'];
  return ['success', (last.userName || 'The user') + ' ' + ARRIVED[last.operation]];
}

function showProvisionResult(answer, received) {
  const [kind, text] = describeReceived(received);
  const unclear = answer.status === 'Unknown';
  const explanation = el('details', unclear ? 'muted' : '',
      el('summary', '', unclear ? 'Technical details' : 'Entra\'s answer: ' + answer.status), details([
        ['Received', received.map(event => event.operation).join(', ')],
        ['Error code', answer.errorCode, 'mono'],
        [unclear ? 'Entra\'s answer' : 'Description', answer.description],
        ...answer.steps.map(step => [step.name, [step.status, step.description].filter(Boolean).join(': ')])]));
  explanation.open = !unclear;
  $('provision-result').replaceChildren(notice(kind, text), unclear ? explanation
      : notice({ Success: 'success', Skipped: 'warning' }[answer.status] || 'error', explanation));
}

// ---- page ----

function renderButtons() {
  const ready = auth.authenticated && action === null;
  $('run').disabled = !ready || isActive();
  $('cleanup').disabled = !ready || isActive();
  $('new-token').disabled = !ready || isActive();
  $('provision').disabled = !ready || isActive();
  $('refresh').disabled = !ready;
  $('sign-out').disabled = action !== null;
}

function tick() {
  if (!auth.authenticated) return;
  renderExpiry();
  // The server stops using the sign-in one minute early, but its clock may differ from the browser's.
  if (Date.parse(auth.expiresAt) - Date.now() < 60000 && Date.now() >= nextAuthCheck) {
    nextAuthCheck = Date.now() + AUTH_CHECK_MS;
    loadAuth();
  }
}

async function start() {
  showAuthError();
  $('banner-close').addEventListener('click', () => { $('banner').hidden = true; });
  $('sign-out').addEventListener('click', signOut);
  $('run').addEventListener('click', startSetup);
  $('cleanup').addEventListener('click', cleanUp);
  $('new-token').addEventListener('click', createFallbackToken);
  $('refresh').addEventListener('click', () => perform('refresh', 'provision-result', fetchProof));
  $('provision-form').addEventListener('submit', provisionOnDemand);
  renderRun();
  renderResources();
  renderSecret();
  renderGuide();
  fillTable('users', 5, 'Sign in to see the received users.', []);
  fillTable('events', 5, 'Sign in to see the requests from Entra.', []);
  await loadAuth();
  setInterval(tick, 1000);
  if (auth.authenticated) {
    await Promise.all([
      loadLatestRun().catch(error => $('run-message').replaceChildren(errorNotice(error))),
      loadProof()]);
  }
}

start();
