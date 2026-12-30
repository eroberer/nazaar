// Lets the user pick a model from Bifrost's list, or type any name.
(() => {
  const texts = document.getElementById('texts').dataset;
  const dialog = document.getElementById('settings-dialog');
  const box = dialog.querySelector('.combobox');
  const input = box.querySelector('input');
  const list = box.querySelector('ul');
  const status = document.getElementById('models-status');
  const url = document.getElementById('bifrost-url');
  const key = document.getElementById('bifrost-key');
  let models = [];
  let latest = 0;
  let loaded = '';

  const selected = () => list.querySelector('[aria-selected="true"]');

  const select = item => {
    selected()?.setAttribute('aria-selected', 'false');
    item?.setAttribute('aria-selected', 'true');
    item?.scrollIntoView({ block: 'nearest' });
    if (item) input.setAttribute('aria-activedescendant', item.id);
    else input.removeAttribute('aria-activedescendant');
  };

  const close = () => {
    list.hidden = true;
    input.setAttribute('aria-expanded', 'false');
    select(null);
  };

  const open = filter => {
    const words = filter.toLowerCase().split(/\s+/).filter(Boolean);
    const found = models.filter(name => words.every(word => name.toLowerCase().includes(word)));
    list.replaceChildren(...found.map((name, index) => {
      const item = document.createElement('li');
      item.id = `model-${index}`;
      item.role = 'option';
      item.setAttribute('aria-selected', 'false');
      item.textContent = name;
      return item;
    }));
    list.hidden = !found.length;
    input.setAttribute('aria-expanded', String(!list.hidden));
    select(null);
  };

  const pick = item => {
    input.value = item.textContent;
    close();
  };

  const load = async () => {
    const wanted = JSON.stringify([url.value.trim(), key.value.trim()]);
    if (wanted === loaded) return;
    loaded = wanted;
    const request = ++latest;
    models = [];
    close();
    status.textContent = '';
    if (!url.value.trim() || !url.validity.valid) return;
    status.textContent = texts.modelsLoading;
    let answer;
    try {
      const body = new URLSearchParams({ bifrostUrl: url.value.trim(), bifrostKey: key.value.trim() });
      const response = await fetch(box.dataset.address, { method: 'POST', body });
      answer = response.ok ? await response.json() : {};
    } catch {
      answer = {};
    }
    if (request !== latest) return;
    models = answer.models ?? [];
    if (models.length) {
      status.textContent = models.length === 1 ? texts.modelsOne : texts.modelsCount.replace('{0}', models.length);
      if (document.activeElement === input) open(input.value);
    } else {
      status.textContent = `${answer.error ?? texts.modelsNone} ${texts.modelsType}`;
    }
  };

  input.addEventListener('focus', () => open(''));
  input.addEventListener('click', () => { if (list.hidden) open(''); });
  input.addEventListener('input', () => open(input.value));
  input.addEventListener('blur', close);
  input.addEventListener('keydown', event => {
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      if (list.hidden) open('');
      const down = event.key === 'ArrowDown';
      const next = down ? selected()?.nextElementSibling : selected()?.previousElementSibling;
      select(next ?? (down ? list.firstElementChild : list.lastElementChild));
    } else if (event.key === 'Enter' && selected()) {
      // Picks the model instead of saving the settings.
      event.preventDefault();
      pick(selected());
    } else if (event.key === 'Escape' && !list.hidden) {
      // Closes only the list, not the whole pop-up.
      event.preventDefault();
      event.stopPropagation();
      close();
    }
  });
  // Before the field loses the focus, which would close the list.
  list.addEventListener('mousedown', event => {
    event.preventDefault();
    if (event.target.matches('li')) pick(event.target);
  });
  url.addEventListener('change', load);
  key.addEventListener('change', load);
  dialog.addEventListener('settings-opened', () => { loaded = ''; load(); });
  if (dialog.open) load();
})();
