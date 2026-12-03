(function () {
  try {
    var saved = localStorage.getItem('ch-theme');
    var dark = saved ? saved === 'dark' : window.matchMedia('(prefers-color-scheme: dark)').matches;
    if (dark) document.documentElement.classList.add('dark');
    var locale = localStorage.getItem('ch-locale');
    if (locale !== 'en' && locale !== 'es') {
      var browserLanguage = (
        (navigator.languages && navigator.languages[0]) ||
        navigator.language ||
        ''
      ).toLowerCase();
      locale = browserLanguage.indexOf('en') === 0 ? 'en' : 'es';
    }
    document.documentElement.lang = locale;
  } catch (e) {}
})();
