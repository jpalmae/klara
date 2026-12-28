const play = document.querySelector('#play');
const wave = document.querySelector('.wave');
const feedback = document.querySelector('#status');
const synth = window.speechSynthesis;
let active;

for (let i = 0; i < 48; i++) {
  const bar = document.createElement('i');
  bar.style.height = 15 + 82 * Math.abs(Math.sin(i * .37) * Math.cos(i * 1.35)) + '%';
  bar.style.animationDelay = -i * .13 + 's';
  wave.append(bar);
}

function reset() {
  active = null;
  play.textContent = 'Escuchar ejemplo';
  play.classList.remove('playing');
  wave.classList.remove('speaking');
}

function stop() {
  if (!active) return;
  reset();
  synth.cancel();
}

if (synth && window.SpeechSynthesisUtterance) {
  play.hidden = false;
  play.addEventListener('click', () => {
    if (active) return stop();
    feedback.textContent = '';
    const sample = new SpeechSynthesisUtterance(document.querySelector('#description').textContent);
    sample.lang = 'es-MX';
    sample.onend = () => {
      if (active === sample) reset();
    };
    sample.onerror = () => {
      if (active !== sample) return;
      reset();
      feedback.textContent = 'No se pudo reproducir la voz. Puedes leer el ejemplo debajo de la imagen.';
    };
    active = sample;
    play.textContent = 'Detener ejemplo';
    play.classList.add('playing');
    wave.classList.add('speaking');
    synth.speak(sample);
  });
  window.addEventListener('pagehide', stop);
}
