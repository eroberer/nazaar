// Runs a review and shows its progress. The page has four views: the open pull requests, waiting, result and failure.
(() => {
  const texts = document.getElementById('texts').dataset;
  const main = document.querySelector('main');
  const form = document.getElementById('review-form');
  const url = form.elements.url;
  const clear = form.querySelector('.clear');
  const submit = form.querySelector('.primary');
  const error = document.getElementById('url-error');
  const retry = form.querySelector('.failure button');
  const open = document.getElementById('open');
  const waiting = document.getElementById('waiting');
  const title = waiting.querySelector('h2');
  const steps = [...waiting.querySelectorAll('li')];
  const parts = waiting.querySelector('.parts');
  const first = waiting.querySelector('.first');
  const queued = waiting.querySelector('.queued');
  const time = waiting.querySelector('.time');
  const status = waiting.querySelector('[role="status"]');
  const result = document.getElementById('result');
  const SAMPLE = 'https://git.example.com/projects/SHOP/repos/orders/pull-requests/42';
  const share = document.getElementById('share');
  const HOME = share.dataset.home;
  let running = null;
  let clock;
  // The short name of the review on the page, such as SHOP/orders/42. Empty when there is nothing to share.
  let shared = '';

  const shorten = link => {
    let path;
    try { path = decodeURI(new URL(link.trim()).pathname); } catch { return ''; }
    const found = path.match(/^(?:.*)\/(projects|users)\/([\w.~-]+)\/repos\/([\w.~-]+)\/pull-requests\/(\d+)(?:\/|$)/);
    return found ? `${found[1] === 'users' ? '~' : ''}${found[2]}/${found[3]}/${found[4]}` : '';
  };

  // The pull request that the page's own address names, on the user's own Bitbucket. Null when it names none.
  const linked = () => {
    const found = location.pathname.slice(HOME.length).match(/^([\w.~-]+)\/([\w.~-]+)\/(\d+)$/);
    if (!found) return null;
    const owner = found[1].startsWith('~') ? `users/${found[1].slice(1)}` : `projects/${found[1]}`;
    const server = (readSettings().bitbucketUrl ?? '').trim().replace(/\/+$/, '');
    return `${server}/${owner}/repos/${found[2]}/pull-requests/${found[3]}`;
  };

  const show = view => {
    const busy = view === 'waiting';
    main.classList.toggle('start', view === 'open');
    open.hidden = view !== 'open';
    waiting.hidden = !busy;
    waiting.classList.remove('compact');
    clear.hidden = view === 'open';
    share.hidden = view === 'open' || !shared;
    submit.disabled = busy;
    url.readOnly = busy;
    if (!busy) clearInterval(clock);
  };

  const fail = (message = '', canRetry = false) => {
    error.textContent = message;
    retry.hidden = !canRetry;
    url.setAttribute('aria-invalid', String(Boolean(message) && !canRetry));
  };

  const startClock = (elapsed = 0) => {
    const started = Date.now() - elapsed * 1000;
    const tick = () => {
      const seconds = Math.floor((Date.now() - started) / 1000);
      time.textContent = `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;
    };
    clearInterval(clock);
    clock = setInterval(tick, 1000);
    tick();
  };

  const showProgress = progress => {
    if (progress.title) title.textContent = progress.title;
    // Someone else started this review earlier.
    if (progress.elapsed) startClock(progress.elapsed);
    const shown = { DOWNLOAD: 'RELATED', QUEUED: 'READING' }[progress.step] ?? progress.step;
    const now = steps.findIndex(step => step.dataset.step === shown);
    steps.forEach((step, index) => {
      step.className = index < now ? 'done' : index === now ? 'now' : '';
    });
    first.hidden = progress.step !== 'DOWNLOAD';
    queued.hidden = progress.step !== 'QUEUED';
    parts.textContent = progress.parts > 1 ? texts.parts.replace('{0}', progress.done).replace('{1}', progress.parts) : '';
    const text = steps[now].textContent.trim();
    if (status.textContent !== text) status.textContent = text;
  };

  // A newer result replaces an older one. What the user has opened stays open.
  const showResult = html => {
    const opened = new Map([...result.querySelectorAll('[data-key]')].map(item => [item.dataset.key, item.open]));
    result.innerHTML = html;
    showLocalTimes(result);
    result.querySelectorAll('[data-key]').forEach(item => { item.open = opened.get(item.dataset.key) ?? item.open; });
  };

  // The answer arrives as lines of JSON. Empty lines only keep the connection open.
  async function* messages(response) {
    const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
    let rest = '';
    for (let chunk = await reader.read(); !chunk.done; chunk = await reader.read()) {
      const lines = (rest + chunk.value).split('\n');
      rest = lines.pop();
      yield* lines.filter(Boolean).map(line => JSON.parse(line));
    }
  }

  const shareLink = () => (share.dataset.address ? `${share.dataset.address}/` : location.origin + HOME) + shared;

  // Shows the saved review when there is one, unless the user wants a new one.
  const review = async (again = false, body = new URLSearchParams(new FormData(form))) => {
    if (again) body.set('again', 'true');
    running?.abort();
    const mine = running = new AbortController();
    let started = false;
    shared = body.has('bitbucketUrl') ? shorten(body.get('url')) : '';
    share.querySelector('.path').textContent = shareLink().replace(/^https?:\/\//, '');
    fail();
    result.replaceChildren();
    title.textContent = '';
    status.textContent = '';
    showProgress({ step: 'READING' });
    show('waiting');
    startClock();
    // Shows the short link in the address bar, and makes the browser's back button return to the list.
    history[history.state?.review ? 'replaceState' : 'pushState']({ review: true }, '', HOME + shared);
    try {
      const response = await fetch(form.action, { method: 'POST', body, signal: mine.signal });
      if (!response.ok) throw new Error(response.status);
      for await (const message of messages(response)) {
        if (mine !== running) return;
        if (message.html) {
          const isFirst = !result.hasChildNodes();
          showResult(message.html);
          show('result');
          if (isFirst) result.querySelector('h2').focus({ preventScroll: true });
          return;
        }
        if (message.partial) {
          showResult(message.partial);
          waiting.classList.add('compact');
          continue;
        }
        if (message.error) {
          // A wrong link fails before the review starts. Trying the same link again would not help.
          show(started ? 'failure' : 'open');
          if (!started) history.replaceState(null, '', HOME);
          fail(message.error, started);
          return;
        }
        started = true;
        showProgress(message);
      }
      throw new Error('The answer ended early.');
    } catch {
      if (mine !== running) return;
      show('failure');
      fail(texts.disconnected, true);
    }
  };

  // Closing the connection also stops the review on the server.
  const reset = () => {
    running?.abort();
    running = null;
    shared = '';
    if (history.state?.review) history.replaceState(null, '', HOME);
    form.reset();
    fail();
    result.replaceChildren();
    show('open');
    scrollTo({ top: 0 });
    url.focus();
    document.dispatchEvent(new Event('review-cleared'));
  };

  form.addEventListener('submit', event => {
    event.preventDefault();
    if (!askForSettings()) review();
  });
  result.addEventListener('click', event => {
    if (event.target.closest('.again') && !askForSettings()) review(true);
  });
  // Without settings, the app answers with its sample.
  open.querySelector('.sample').addEventListener('click', () => {
    url.value = SAMPLE;
    review(false, new URLSearchParams({ url: SAMPLE }));
  });
  clear.addEventListener('click', () => {
    if (history.state?.review) history.back();
    else reset();
  });
  const shareButton = share.querySelector('button');
  const shareText = shareButton.textContent;
  shareButton.addEventListener('click', async () => {
    try {
      await copyText(shareLink());
      shareButton.textContent = shareButton.dataset.copied;
    } catch {
      shareButton.textContent = texts.copyFailed;
    }
    shareButton.focus();
    setTimeout(() => { shareButton.textContent = shareText; }, 2000);
  });

  const openLink = link => {
    url.value = link;
    // The field has the focus, and would show the end of the link otherwise.
    url.setSelectionRange(0, 0);
    url.scrollLeft = 0;
    review();
  };
  window.addEventListener('popstate', () => {
    if (history.state?.review && linked() && !settingsMissing()) openLink(linked());
    else reset();
  });
  // Opens the review of a shared link, once the other scripts are ready and the settings are filled in.
  document.addEventListener('DOMContentLoaded', () => {
    if (!linked()) {
      history.replaceState(null, '', HOME);
      return;
    }
    const start = () => {
      if (settingsMissing()) return;
      document.removeEventListener('settings-changed', start);
      const link = linked();
      // Puts the list behind the review, for the back button and Clear.
      if (!history.state?.review) history.replaceState(null, '', HOME);
      openLink(link);
    };
    document.addEventListener('settings-changed', start);
    start();
  });
})();
