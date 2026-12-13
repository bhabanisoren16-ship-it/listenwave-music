(() => {
  if (!window.WaveAuth) return;
  const navLink = document.querySelector('[data-auth-nav]');
  if (!navLink) return;
  const loginHref = navLink.getAttribute('href') || '/login/';
  const accountHref = navLink.getAttribute('data-account-href') || '/account/';
  window.WaveAuth.syncNavLinks(loginHref, accountHref);
})();
