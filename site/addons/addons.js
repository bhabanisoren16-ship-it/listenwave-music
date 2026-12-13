(() => {
  const nav = document.getElementById('nav');
  const onScroll = () => nav.classList.toggle('scrolled', scrollY > 8);
  addEventListener('scroll', onScroll, { passive: true });
  onScroll();

  // Copy buttons: the code next to them, without the button's own label.
  for (const button of document.querySelectorAll('.copy')) {
    button.addEventListener('click', async () => {
      const code = button.closest('.endpoint, .code').querySelector('pre').innerText;
      try { await navigator.clipboard.writeText(code); } catch { return; }
      button.textContent = 'Copied';
      button.setAttribute('data-done', '');
      setTimeout(() => { button.textContent = 'Copy'; button.removeAttribute('data-done'); }, 1600);
    });
  }

  // The contents follow the section being read.
  const links = new Map([...document.querySelectorAll('.toc a')].map((a) => [a.hash.slice(1), a]));
  const spy = new IntersectionObserver((entries) => {
    for (const entry of entries) {
      if (!entry.isIntersecting) continue;
      links.forEach((a) => a.removeAttribute('aria-current'));
      const link = links.get(entry.target.id);
      link?.setAttribute('aria-current', 'true');
      if (matchMedia('(max-width: 900px)').matches) link?.scrollIntoView({ block: 'nearest', inline: 'center' });
    }
  }, { rootMargin: '-30% 0px -60% 0px' });
  links.forEach((_, id) => { const s = document.getElementById(id); if (s) spy.observe(s); });

  // Rise in on first sight.
  const reveal = new IntersectionObserver((entries) => {
    for (const entry of entries) if (entry.isIntersecting) { entry.target.setAttribute('data-in', ''); reveal.unobserve(entry.target); }
  }, { rootMargin: '0px 0px -8% 0px' });
  document.querySelectorAll('.reveal').forEach((el) => reveal.observe(el));

  // The test list remembers its ticks in this browser; it works the same without storage.
  const KEY = 'opentune-addon-checklist';
  const boxes = [...document.querySelectorAll('#checklist input')];
  const progress = document.getElementById('progress');
  let saved = [];
  try { saved = JSON.parse(localStorage.getItem(KEY) || '[]'); } catch {}
  boxes.forEach((box, i) => { box.checked = !!saved[i]; });
  const count = () => {
    const done = boxes.filter((b) => b.checked).length;
    progress.textContent = done === boxes.length ? 'All checks done. Ready to share.' : `${done} of ${boxes.length} checks done`;
  };
  boxes.forEach((box) => box.addEventListener('change', () => {
    count();
    try { localStorage.setItem(KEY, JSON.stringify(boxes.map((b) => b.checked))); } catch {}
  }));
  count();
})();
