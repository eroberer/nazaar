'use strict';

(() => {
  const dialog = document.getElementById('terms-dialog');
  document.getElementById('terms').addEventListener('click', () => {
    dialog.showModal();
    dialog.scrollTop = 0;
  });
})();
