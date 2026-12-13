// Left out with motion off in Settings, or reduced motion in the system, as the rest of the opening is.
try {
  var a = JSON.parse(localStorage.getItem('opentune:appearance') || '{}');
  if (a.motion === false || matchMedia('(prefers-reduced-motion: reduce)').matches) {
    var s = document.getElementById('ot-splash');
    if (s) s.remove();
  }
} catch (e) {}
