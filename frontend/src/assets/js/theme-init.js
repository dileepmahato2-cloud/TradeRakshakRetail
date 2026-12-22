// Applies the saved theme before anything draws. A file, not an inline script, so the
// Content-Security-Policy can allow scripts from this site only (script-src 'self').
// Same key, choices and default as src/app/core/services/theme.service.ts.
(function () {
  var t = 'dark';
  try {
    var c = localStorage.getItem('tr_theme') || 'dark';
    t = c === 'system'
      ? (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light')
      : (c === 'light' || c === 'contrast' ? c : 'dark');
  } catch (e) {}
  document.documentElement.setAttribute('data-theme', t);
})();
