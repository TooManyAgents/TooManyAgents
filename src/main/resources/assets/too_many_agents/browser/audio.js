// A screen is a place in the world, so its sound is too. Everything this frame plays goes through one gain and one
// pan, which the game sets from where the player stands. Media that Web Audio can't take is turned down by its
// volume alone, so it fades with distance but stays centered. While other players listen to a shared screen, what
// goes through each gain is recorded for them as it is before it, so this player's own gain doesn't reach them.
(() => {
  if (window.__screenAudio) return;
  window.__screenAudio = true;
  const SMOOTH = 0.03;
  let gain = 0, pan = 0, reported = false;
  // The recording the game asked for, a new number each time it starts again; 0 for none.
  let recording = 0;
  // The first gain arrives a moment after this frame reports; speech waits for it.
  let told = false;
  const untold = [];

  // Tells the game this frame makes sound, and what gain and pan it has, and what to record. The game answers once
  // they differ, where only this script hears it: a page can't set its own. Each answer is asked for again.
  const query = window.cefQuery;
  let heardLast = '';
  const listen = () => query({request: 'screen-audio:' + heardLast, onSuccess: heard});
  const report = () => {
    if (reported || !query) return;
    reported = true;
    listen();
  };

  // Web Audio: whatever the page connects to a context's destination goes to that context's mix, then its gain and
  // pan, instead.
  const connect = AudioNode.prototype.connect, disconnect = AudioNode.prototype.disconnect;
  const outputs = new Map();
  let contexts = 0;
  const output = context => {
    let out = outputs.get(context);
    if (!out) {
      out = {id: ++contexts, mix: new GainNode(context), gain: new GainNode(context, {gain}), pan: new StereoPannerNode(context, {pan})};
      connect.call(out.mix, out.gain);
      connect.call(out.gain, out.pan);
      connect.call(out.pan, context.destination);
      outputs.set(context, out);
      context.addEventListener('statechange', () => {
        if (context.state === 'closed') outputs.delete(context);
        record(context, out);
      });
      record(context, out);
      report();
    }
    return out.mix;
  };

  // A context's mix is recorded while it runs, in chunks the game sends on as they come. A context that stops and
  // starts again begins a new recording, as each new one does: a listener can only join one where it starts.
  const Recorder = window.MediaRecorder, toBase64 = Uint8Array.prototype.toBase64;
  const record = (context, out) => {
    if (out.recorder && out.recorder.state !== 'inactive') out.recorder.stop();
    out.recorder = null;
    if (!recording || context.state !== 'running' || !Recorder) return;
    if (!out.tap) {
      out.tap = new MediaStreamAudioDestinationNode(context);
      connect.call(out.mix, out.tap);
      // Silence is recorded too, or the recording would skip the time nothing played.
      const silence = new ConstantSourceNode(context, {offset: 0});
      connect.call(silence, out.tap);
      silence.start();
    }
    const recorder = out.recorder = new Recorder(out.tap.stream, {mimeType: 'audio/webm;codecs=opus', audioBitsPerSecond: 64000});
    const prefix = `screen-sound:${recording},${out.id},`;
    let sending = Promise.resolve(), start = 1;
    recorder.addEventListener('dataavailable', event => {
      if (out.recorder !== recorder || !event.data.size) return;
      const first = start;
      start = 0;
      // In order, though each chunk's bytes come a moment later.
      sending = sending.then(() => event.data.arrayBuffer()).then(bytes => {
        if (out.recorder === recorder) query({request: prefix + first + ',' + toBase64.call(new Uint8Array(bytes))});
      });
    });
    // Chromium makes a chunk every 60 ms at most; the sooner each goes, the sooner listeners hear it.
    recorder.start(40);
  };
  // An offline context renders to a buffer, not to the speakers.
  const speakers = node => node instanceof AudioDestinationNode && node.context instanceof AudioContext;
  AudioNode.prototype.connect = function(target, from) {
    if (!speakers(target)) return connect.apply(this, arguments);
    connect.call(this, output(target.context), from ?? 0);
    return target;
  };
  AudioNode.prototype.disconnect = function(target, ...rest) {
    if (!speakers(target)) return disconnect.apply(this, arguments);
    return disconnect.call(this, output(target.context), ...rest);
  };

  // Media elements start out scaled by volume. The page still reads and writes the volume it chose.
  const volume = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'volume');
  const chosen = new WeakMap();
  // Every media element found, weakly.
  const elements = new Set(), known = new WeakSet();
  const know = element => {
    if (known.has(element)) return;
    known.add(element);
    elements.add(new WeakRef(element));
  };
  Object.defineProperty(HTMLMediaElement.prototype, 'volume', {
    configurable: true, enumerable: true,
    get() { return chosen.has(this) ? chosen.get(this) : volume.get.call(this); },
    set(value) {
      value = Number(value);
      // The native setter refuses a volume outside 0 to 1.
      if (!chosen.has(this) || !(value >= 0 && value <= 1)) return volume.set.call(this, value);
      chosen.set(this, value);
      volume.set.call(this, value * gain);
    }
  });
  const unscale = element => {
    if (!chosen.has(element)) return;
    volume.set.call(element, chosen.get(element));
    chosen.delete(element);
  };

  // Where Web Audio can read an element's sound, the element moves into a context of ours, which pans it too.
  // A cross-origin source without CORS would play silence there, and so would a stream or encrypted media. An
  // element can't move back: one that later changes to such a source goes silent.
  const sources = new WeakMap(), pageOwned = new WeakSet(), handed = new WeakSet();
  let mediaContext = null;
  const readable = element => {
    if (element.mediaKeys) return false;
    if (element.srcObject) return !(element.srcObject instanceof MediaStream);
    if (!element.currentSrc) return false;
    if (element.crossOrigin !== null) return true;
    const url = new URL(element.currentSrc);
    return url.protocol === 'blob:' || url.protocol === 'data:' || (url.origin === location.origin && url.origin !== 'null');
  };
  // Chromium never collects an element that has moved, so one a page makes for a single short sound stays put:
  // a page that makes them all day would pile them up.
  const passing = element => !element.isConnected && !element.loop && !(element.duration >= 10);
  const move = element => {
    if (element.paused || !chosen.has(element) || !readable(element) || passing(element)) return;
    if (!mediaContext) {
      // A context made before the player has used the page wouldn't start, and Chromium warns about each one.
      if (!navigator.userActivation.hasBeenActive) return;
      mediaContext = new AudioContext();
      mediaContext.addEventListener('statechange', () => {
        for (const ref of elements) { const waiting = ref.deref(); if (waiting) move(waiting); }
      });
    }
    if (mediaContext.state !== 'running') { mediaContext.resume(); return; }
    const source = createSource.call(mediaContext, element);
    connect.call(source, output(mediaContext));
    sources.set(element, source);
    unscale(element);
    for (const type of ['play', 'playing', 'pause', 'ended', 'emptied']) element.addEventListener(type, () => rest(element));
    rest(element);
  };

  // The context runs only while something in it plays, so a page that has gone quiet lets the audio device rest.
  // It wakes as an element starts, since a media element stalls while its context is suspended.
  const playing = new Set();
  let resting = 0;
  const rest = element => {
    if (element.paused || element.ended) playing.delete(element); else playing.add(element);
    clearTimeout(resting);
    if (playing.size) mediaContext.resume();
    else resting = setTimeout(() => mediaContext.suspend(), 5000);
  };

  const adopt = element => {
    if (!(element instanceof HTMLMediaElement) || sources.has(element) || pageOwned.has(element)) return;
    if (!chosen.has(element)) {
      know(element);
      chosen.set(element, volume.get.call(element));
      volume.set.call(element, chosen.get(element) * gain);
      // An element outside the document is only reachable here.
      for (const type of ['loadstart', 'playing']) element.addEventListener(type, () => move(element));
      report();
    }
    move(element);
  };

  // A page that wants an element in its own graph gets it. One already moved is handed over as a stream, once:
  // asking again fails as it would for any element that has a source.
  const createSource = AudioContext.prototype.createMediaElementSource;
  AudioContext.prototype.createMediaElementSource = function(element) {
    const source = sources.get(element);
    if (!source || handed.has(element)) {
      const node = createSource.call(this, element);
      know(element);
      pageOwned.add(element);
      unscale(element);
      return node;
    }
    handed.add(element);
    const bridge = new MediaStreamAudioDestinationNode(mediaContext);
    disconnect.call(source);
    connect.call(source, bridge);
    const node = this.createMediaStreamSource(bridge.stream);
    Object.defineProperty(node, 'mediaElement', {value: element});
    return node;
  };
  // The node's constructor asks for the same thing.
  window.MediaElementAudioSourceNode = new Proxy(MediaElementAudioSourceNode, {
    construct: (target, [context, options]) => context.createMediaElementSource(options.mediaElement)
  });

  // Elements are found as they load or play: in the document, in shadow trees, or held only by a script.
  const watch = root => { for (const type of ['loadstart', 'play']) root.addEventListener(type, event => adopt(event.target), true); };
  watch(document);
  const attachShadow = Element.prototype.attachShadow;
  Element.prototype.attachShadow = function() {
    const root = attachShadow.apply(this, arguments);
    watch(root);
    return root;
  };
  const play = HTMLMediaElement.prototype.play;
  HTMLMediaElement.prototype.play = function() {
    adopt(this);
    return play.apply(this, arguments);
  };
  // When this runs after the page began, some are already there.
  for (const element of document.querySelectorAll('audio, video')) adopt(element);

  // Speech is spoken by the system, outside Web Audio: an utterance keeps the gain it began with and isn't panned.
  if (window.SpeechSynthesis) {
    const speak = SpeechSynthesis.prototype.speak;
    // The volume the page gave each utterance being spoken, put back when it ends.
    const spoken = new WeakMap();
    const restore = event => {
      if (!spoken.has(event.target)) return;
      event.target.volume = spoken.get(event.target);
      spoken.delete(event.target);
    };
    SpeechSynthesis.prototype.speak = function(utterance) {
      if (!(utterance instanceof SpeechSynthesisUtterance)) return speak.apply(this, arguments);
      report();
      const say = () => {
        if (!spoken.has(utterance)) spoken.set(utterance, utterance.volume);
        utterance.volume = spoken.get(utterance) * gain;
        for (const type of ['end', 'error']) utterance.addEventListener(type, restore);
        speak.call(this, utterance);
      };
      if (told) say(); else untold.push(say);
    };
  }

  function heard(message) {
    heardLast = message;
    listen();
    const values = message.split(',').map(Number);
    [gain, pan] = values;
    told = true;
    if ((values[2] || 0) !== recording) {
      recording = values[2] || 0;
      for (const [context, out] of outputs) record(context, out);
    }
    for (const say of untold.splice(0)) say();
    for (const [context, out] of outputs) {
      out.gain.gain.setTargetAtTime(gain, context.currentTime, SMOOTH);
      out.pan.pan.setTargetAtTime(pan, context.currentTime, SMOOTH);
    }
    for (const ref of elements) {
      const element = ref.deref();
      if (!element) elements.delete(ref);
      else if (chosen.has(element)) volume.set.call(element, chosen.get(element) * gain);
    }
  }

  // A paused game freezes the page, and Chromium pauses a frozen page's media for good. What was playing then
  // plays on when the page resumes.
  let interrupted = [];
  document.addEventListener('freeze', () => {
    interrupted = [...elements].map(ref => ref.deref()).filter(element => element && !element.paused);
  });
  document.addEventListener('resume', () => {
    for (const element of interrupted.splice(0)) play.call(element).catch(() => {});
  });
})();
