// Runs before the page's own scripts. When the page asks for a microphone it gets Undertone's converted voice instead.
(() => {
  const port = window.UndertoneMic, media = navigator.mediaDevices;
  if (!port || !media || window.__undertone) return;
  window.__undertone = true;
  const RATE = 16000;
  let ctx, out, frame = 0;

  // Buffers play back to back on one 16 kHz sample clock, so there are no seams between chunks.
  const play = pcm => {
    if (!ctx || ctx.state !== 'running' || !pcm.length) return;
    const now = Math.ceil(ctx.currentTime * RATE);
    if (frame < now + 80) frame = now + 960;               // starting, or ran dry: 60 ms cushion
    if (frame > now + RATE) return;                        // more than a second ahead: drop
    const b = ctx.createBuffer(1, pcm.length, RATE), d = b.getChannelData(0);
    for (let i = 0; i < pcm.length; i++) d[i] = pcm[i] / 32768;
    const s = ctx.createBufferSource(); s.buffer = b; s.connect(out); s.start(frame / RATE); frame += pcm.length;
  };
  port.onmessage = e => {
    if (e.data instanceof ArrayBuffer) return play(new Int16Array(e.data));
    const s = atob(e.data), b = new Uint8Array(s.length); for (let i = 0; i < s.length; i++) b[i] = s.charCodeAt(i);
    play(new Int16Array(b.buffer));
  };

  const track = async () => {
    if (!ctx) { ctx = new AudioContext({ sampleRate: RATE, latencyHint: 'interactive' }); out = ctx.createMediaStreamDestination(); }
    if (ctx.state !== 'running') await Promise.race([ctx.resume(), new Promise(r => setTimeout(r, 500))]);
    port.postMessage('open');
    const t = out.stream.getAudioTracks()[0].clone();
    const settings = { deviceId: 'default', groupId: 'undertone', sampleRate: RATE, channelCount: 1, echoCancellation: false, noiseSuppression: false, autoGainControl: false };
    Object.defineProperties(t, { label: { value: 'Undertone voice' }, getSettings: { value: () => settings }, applyConstraints: { value: async () => {} } });
    return t;
  };
  const original = media.getUserMedia.bind(media);
  const getUserMedia = async c => {
    if (!c || !c.audio) return original(c);
    const stream = new MediaStream([await track()]);
    if (c.video) (await original({ video: c.video })).getVideoTracks().forEach(t => stream.addTrack(t));
    return stream;
  };
  const list = media.enumerateDevices.bind(media);
  const enumerateDevices = async () => [{ deviceId: 'default', kind: 'audioinput', label: 'Undertone voice', groupId: 'undertone', toJSON() { return { ...this }; } }, ...(await list().catch(() => [])).filter(d => d.kind !== 'audioinput')];
  // Writable, because call sites wrap these functions themselves and crash on load if they can't.
  const put = (name, value) => { for (const o of [MediaDevices.prototype, media]) Object.defineProperty(o, name, { value, configurable: true, writable: true, enumerable: true }); };
  put('getUserMedia', getUserMedia); put('enumerateDevices', enumerateDevices);
  if (navigator.permissions) { const q = navigator.permissions.query.bind(navigator.permissions); navigator.permissions.query = d => d && d.name === 'microphone' ? Promise.resolve({ name: 'microphone', state: 'granted', onchange: null, addEventListener() {}, removeEventListener() {} }) : q(d); }
})();
