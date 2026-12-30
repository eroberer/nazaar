// Copies a finding as a comment, for the user to paste into Bitbucket. Nothing is sent anywhere.
(() => {
  const texts = document.getElementById('texts').dataset;
  // The clipboard API needs HTTPS or localhost. The older way also works on a plain company address.
  const copy = async text => {
    if (navigator.clipboard) return navigator.clipboard.writeText(text);
    const field = document.createElement('textarea');
    field.value = text;
    field.className = 'visually-hidden';
    document.body.append(field);
    field.select();
    const copied = document.execCommand('copy');
    field.remove();
    if (!copied) throw new Error('Copying is blocked.');
  };

  window.copyText = copy;

  document.getElementById('result').addEventListener('click', async event => {
    const button = event.target.closest('.copy');
    if (!button) return;
    // The button is inside the line that opens the finding, which should stay as it is.
    event.preventDefault();
    try {
      await copy(button.dataset.copy);
      button.textContent = texts.copied;
    } catch {
      button.textContent = texts.copyFailed;
    }
    button.focus();
    setTimeout(() => { button.textContent = texts.copy; }, 2000);
  });
})();
