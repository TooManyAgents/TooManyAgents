// Another player's shared screen, heard here. Their page records each of its audio contexts as a WebM stream, sent
// in chunks the game passes on (ScreenHearing), and each stream plays through an audio element of its own, which
// audio.js routes through the gain and pan the game sets from where this player stands. A stream can only be joined
// where it starts, so until then its chunks are skipped.
(() => {
  const TYPE = 'audio/webm;codecs=opus';
  // Playback keeps a little sound in hand against chunks that come late. The least it had over the last second is what
  // it could have done without: it plays a little faster until that is near SPARE. Far behind, it jumps.
  const SPARE = 0.08, JUMP = 0.5;
  const streams = new Map();
  // How far behind the newest sound playback was on average over the last second, and how often it ran out or jumped.
  let stalls = 0, jumps = 0, behind = 0;

  const stream = id => {
    let s = streams.get(id);
    if (!s) {
      const audio = document.body.appendChild(document.createElement('audio'));
      // Running out counts once playback goes on, so a stream that ended isn't a stall.
      audio.addEventListener('waiting', () => { s.starved = audio.currentTime > 0 && !audio.seeking; });
      audio.addEventListener('playing', () => {
        if (s.starved) stalls++;
        s.starved = false;
      });
      streams.set(id, s = {audio, source: null, buffer: null, queue: [], url: '', least: Infinity, spare: 0, joined: false, starved: false});
    }
    return s;
  };

  const begin = s => {
    const source = s.source = new MediaSource();
    s.buffer = null;
    s.joined = s.starved = false;
    s.queue = [];
    URL.revokeObjectURL(s.url);
    s.url = URL.createObjectURL(source);
    source.addEventListener('sourceopen', () => {
      if (s.source !== source) return;
      s.buffer = source.addSourceBuffer(TYPE);
      // A recording that skipped some time plays on without the gap.
      s.buffer.mode = 'sequence';
      s.buffer.addEventListener('updateend', () => feed(s));
      feed(s);
    }, {once: true});
    s.audio.src = s.url;
    s.audio.play().catch(() => {});
  };

  // Everything that has come goes in at once, so a stream is joined at its newest sound. Bytes that won't append
  // leave the stream waiting for its next start.
  const feed = s => {
    if (!s.buffer || s.buffer.updating || !s.queue.length) return;
    const bytes = new Uint8Array(s.queue.reduce((length, chunk) => length + chunk.length, 0));
    let at = 0;
    for (const chunk of s.queue.splice(0)) {
      bytes.set(chunk, at);
      at += chunk.length;
    }
    try { s.buffer.appendBuffer(bytes); }
    catch { s.source = s.buffer = null; s.queue = []; }
  };

  const take = (id, start, bytes) => {
    const s = stream(id);
    if (start) begin(s);
    else if (!s.source) return;
    s.queue.push(bytes);
    feed(s);
  };

  let ticks = 0, lags = 0, counted = 0;
  setInterval(() => {
    const second = ++ticks % 20 === 0;
    for (const s of streams.values()) {
      const audio = s.audio, buffered = audio.buffered;
      if (!s.source || !buffered.length) continue;
      const start = buffered.start(buffered.length - 1), end = buffered.end(buffered.length - 1);
      // A stream is joined near its newest sound, which may be well past its start.
      if (!s.joined || end - audio.currentTime > JUMP || audio.currentTime < start) {
        audio.currentTime = Math.max(start, end - 2 * SPARE);
        if (s.joined) jumps++;
        s.joined = true;
      }
      const lag = end - audio.currentTime;
      s.least = Math.min(s.least, lag);
      lags += lag;
      counted++;
      if (second) {
        s.spare = s.least;
        s.least = Infinity;
        // A tenth faster isn't heard as a change of pitch.
        audio.playbackRate = s.spare > 2 * SPARE ? 1.1 : 1;
      }
      if (audio.paused) audio.play().catch(() => {});
      if (s.buffer && !s.buffer.updating && buffered.start(0) < audio.currentTime - 20) s.buffer.remove(0, audio.currentTime - 10);
    }
    if (second) {
      behind = counted ? lags / counted : 0;
      lags = counted = 0;
    }
  }, 50);

  // Asks the game for what has come, with how this page is keeping up; it answers once there is some. Each chunk is
  // "track,start,base64", separated by spaces.
  const pull = () => window.cefQuery({
    request: `screen-hear:${Math.round(behind * 1000)},${stalls},${jumps}`,
    onSuccess: message => {
      pull();
      for (const chunk of message.split(' ')) {
        const [id, start, data] = chunk.split(',');
        if (data) take(Number(id), start === '1', Uint8Array.fromBase64(data));
      }
    },
    onFailure: () => setTimeout(pull, 1000)
  });
  pull();
})();
