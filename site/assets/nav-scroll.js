(() => {
  const n = document.getElementById('nav');
  if (!n) return;
  const f = () => n.classList.toggle('scrolled', scrollY > 8);
  addEventListener('scroll', f, { passive: true });
  f();
})();
