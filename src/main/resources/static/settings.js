// Keeps the connection settings in this browser's local storage until the user clears them.
(() => {
  const KEY = 'settings';
  const dialog = document.getElementById('settings-dialog');
  const form = dialog.querySelector('form');
  const language = form.elements.language;
  const texts = document.getElementById('texts').dataset;
  const status = form.querySelector('footer [role="status"]');
  const welcome = form.querySelector('.welcome');
  const fields = [...form.querySelectorAll('input')];

  // The addresses and the model can come from the app's configuration file.
  const defaults = Object.fromEntries(
    fields.filter(field => field.dataset.default).map(field => [field.name, field.dataset.default]));
  const read = () => ({ ...defaults, ...JSON.parse(localStorage.getItem(KEY) ?? '{}') });
  const missing = () => fields.some(field => field.required && !read()[field.name]);
  const fill = values => fields.forEach(field => { field.value = values[field.name] ?? ''; });

  const show = () => {
    fill(read());
    language.value = readLanguage();
    status.textContent = '';
    const asking = missing();
    welcome.hidden = !asking;
    dialog.classList.toggle('asking', asking);
    dialog.showModal();
    (asking ? fields.find(field => field.required && !field.value) : fields[0]).focus();
    dialog.dispatchEvent(new Event('settings-opened'));
  };

  window.readSettings = read;
  window.settingsMissing = missing;
  // Opens Settings when something is missing, and tells whether it did.
  window.askForSettings = () => {
    if (!missing()) return false;
    show();
    return true;
  };

  // Sends the settings with a review, in the request body, never in the address.
  document.getElementById('review-form').addEventListener('formdata', event => {
    Object.entries(read()).forEach(([name, value]) => event.formData.set(name, value));
  });

  const open = document.getElementById('settings');
  open.hidden = false;
  open.addEventListener('click', show);

  form.addEventListener('submit', () => {
    // A value from the configuration file is not saved, so that a later change of the file still counts.
    const values = fields.map(field => [field.name, field.value.trim()])
      .filter(([name, value]) => value && value !== defaults[name]);
    localStorage.setItem(KEY, JSON.stringify(Object.fromEntries(values)));
    document.dispatchEvent(new Event('settings-changed'));
    saveLanguage(language.value);
  });
  form.querySelector('.clear').addEventListener('click', () => {
    localStorage.removeItem(KEY);
    fill(read());
    status.textContent = texts.cleared;
    document.dispatchEvent(new Event('settings-changed'));
    clearLanguage();
    language.value = readLanguage();
  });
  form.querySelector('.close').addEventListener('click', () => dialog.close());
  // Do not leave secrets in the page once the pop-up is closed.
  dialog.addEventListener('close', () => fill({}));

  askForSettings();
})();
