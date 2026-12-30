// Runs before the page is drawn, so the wrong theme never flashes.
// Follows the computer's setting until the user picks a theme, then remembers that choice.
(() => {
  const root = document.documentElement;
  const systemDark = matchMedia('(prefers-color-scheme: dark)');

  // Storage can be blocked by browser settings. The button then works for the current page only.
  const saved = () => {
    try { return localStorage.getItem('theme'); } catch { return null; }
  };
  const save = theme => {
    try { localStorage.setItem('theme', theme); } catch { /* not remembered */ }
  };

  const show = theme => {
    root.dataset.theme = theme;
    const button = document.getElementById('theme');
    if (button) {
      const label = theme === 'dark' ? button.dataset.light : button.dataset.dark;
      button.setAttribute('aria-label', label);
      button.title = label;
      button.hidden = false;
    }
  };
  const refresh = () => show(saved() ?? (systemDark.matches ? 'dark' : 'light'));

  refresh();
  systemDark.addEventListener('change', refresh);
  document.addEventListener('DOMContentLoaded', () => {
    refresh();
    document.getElementById('theme').addEventListener('click', () => {
      const theme = root.dataset.theme === 'dark' ? 'light' : 'dark';
      save(theme);
      show(theme);
    });
  });
})();
