// Runs before the page is drawn. The language is kept in local storage, and a cookie tells it to the app.
(() => {
  const KEY = 'language';
  const page = document.documentElement.lang;

  // Storage can be blocked by browser settings. The page is Turkish then.
  const saved = () => {
    try { return localStorage.getItem(KEY) ?? 'tr'; } catch { return page; }
  };

  // Loads the page again when it is in another language, but only when the app did not know about the choice yet.
  const refresh = () => {
    const cookie = `${KEY}=${saved()}`;
    const known = document.cookie.split('; ').includes(cookie);
    document.cookie = `${cookie}; path=/; max-age=31536000; samesite=lax`;
    if (saved() !== page && !known) location.reload();
  };

  window.readLanguage = saved;
  window.saveLanguage = language => {
    localStorage.setItem(KEY, language);
    refresh();
  };
  window.clearLanguage = () => {
    localStorage.removeItem(KEY);
    refresh();
  };

  // Writes the times in a part of the page the way the user reads them, in their own time zone.
  window.showLocalTimes = part => part.querySelectorAll('time').forEach(time => {
    time.textContent = new Date(time.dateTime)
      .toLocaleString(page === 'tr' ? 'tr-TR' : 'en-GB', { dateStyle: 'medium', timeStyle: 'short' });
  });

  refresh();
})();
