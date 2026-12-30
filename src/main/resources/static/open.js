// Lists the open pull requests on the first screen, ten at a time. The button next to one starts its review.
(() => {
  const texts = document.getElementById('texts').dataset;
  const section = document.getElementById('open');
  const hint = section.querySelector('.hint');
  const list = section.querySelector('.list');
  let latest = 0;

  const note = (text, style) => {
    const line = document.createElement('p');
    line.className = style;
    line.textContent = text;
    return line;
  };

  const page = async start => {
    const { bitbucketUrl, bitbucketToken } = readSettings();
    const body = new URLSearchParams({ bitbucketUrl, bitbucketToken, start });
    const response = await fetch(section.dataset.address, { method: 'POST', body });
    if (!response.ok) throw new Error(response.status);
    const html = document.createElement('template');
    html.innerHTML = await response.text();
    showLocalTimes(html.content);
    return html.content;
  };

  const load = async () => {
    // A slow answer for old settings must not replace a newer one.
    const request = ++latest;
    const { bitbucketUrl, bitbucketToken } = readSettings();
    const connected = Boolean(bitbucketUrl && bitbucketToken);
    hint.hidden = connected;
    list.replaceChildren();
    if (!connected) return;
    list.replaceChildren(note(texts.openLoading, 'muted'));
    let content;
    try {
      content = await page(0);
    } catch {
      content = note(texts.openFailed, 'error');
    }
    if (request === latest) list.replaceChildren(content);
  };

  const loadMore = async button => {
    const request = latest;
    list.querySelector('.error')?.remove();
    button.disabled = true;
    button.textContent = texts.moreLoading;
    let content;
    try {
      content = await page(button.dataset.start);
    } catch {
      content = note(texts.moreFailed, 'error');
    }
    if (request !== latest) return;
    const failure = content.querySelector?.('.error') ?? (content.className === 'error' ? content : null);
    if (failure) {
      button.disabled = false;
      button.textContent = texts.more;
      button.after(failure);
      return;
    }
    // A pull request opened in the meantime moves the others down, so one can arrive twice.
    const known = new Set([...list.querySelectorAll('[data-url]')].map(choice => choice.dataset.url));
    const rows = [...content.querySelectorAll('li')]
      .filter(row => !known.has(row.querySelector('[data-url]').dataset.url));
    const next = content.querySelector('.more-open');
    list.querySelector('ul').append(...rows);
    if (next) button.replaceWith(next);
    else button.remove();
    (rows[0]?.querySelector('a') ?? next)?.focus({ preventScroll: true });
  };

  list.addEventListener('click', event => {
    const button = event.target.closest('button');
    if (!button) return;
    if (button.dataset.start) {
      loadMore(button);
      return;
    }
    const form = document.getElementById('review-form');
    form.elements.url.value = button.dataset.url;
    scrollTo({ top: 0 });
    form.requestSubmit();
  });
  hint.querySelector('.to-settings').addEventListener('click', () => document.getElementById('settings').click());
  document.addEventListener('settings-changed', load);
  document.addEventListener('review-cleared', load);
  load();
})();
