// Tells the game what this page copied, for the desktop's clipboard. Only on Linux, see ScreenClipboard.
(() => {
  if (window.__screenClipboard || !window.cefQuery) return;
  window.__screenClipboard = true;
  const copied = text => window.cefQuery({request: 'screen-copied:' + encodeURIComponent(text.toWellFormed())});
  for (const type of ['copy', 'cut']) {
    let own;
    // Ahead of the page, which may keep the event to itself.
    window.addEventListener(type, event => {
      if (!event.isTrusted) return;
      const text = String(getSelection()), selected = text || getSelection().type === 'Range' ? text : null;
      own = '';
      // A page that puts in its own text may also keep the event from getting any further.
      const data = event.clipboardData, {setData} = data;
      data.setData = (format, value) => {
        setData.call(data, format, value);
        own = data.getData('text/plain');
      };
      // Once Chromium has the copy, so that the game's comes last. Empty for a picture, or for what nobody may see.
      setTimeout(() => {
        const copy = event.defaultPrevented ? own : selected;
        if (copy !== null) copied(copy);
      });
    }, true);
    window.addEventListener(type, event => {
      if (event.defaultPrevented) own = event.clipboardData.types.length ? event.clipboardData.getData('text/plain') : null;
    });
  }
  // A page's copy button fires no event.
  if (!window.Clipboard) return;
  const {write, writeText} = Clipboard.prototype;
  Clipboard.prototype.writeText = async function(text) {
    await writeText.call(this, text);
    copied(String(text));
  };
  Clipboard.prototype.write = async function(items) {
    items = [...items];
    await write.call(this, items);
    const item = items.find(item => item.types.includes('text/plain'));
    copied(item ? await (await item.getType('text/plain')).text() : '');
  };
})();
