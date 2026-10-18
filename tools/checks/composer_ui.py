"""Drive the native composer's keyboard controls through the guarded UI hooks."""
import time


class ComposerUI:
    def __init__(self, ui):
        self.ui = ui

    def state(self):
        state = self.ui('widgets')
        return state.get('inventoryAgents', state).get('composer', {})

    def wait(self, check, timeout=20):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            value = check()
            if value:
                return value
            time.sleep(.1)
        raise AssertionError(('Composer did not become ready', self.state()))

    def control(self, letter):
        return next((c for c in self.state().get('controls', []) if c['letter'] == letter), None)

    def key(self, key):
        # A real letter key has a key event followed by a character event.
        self.ui('key', key=ord(key.upper()) if isinstance(key, str) else key)
        if isinstance(key, str):
            self.ui('dev_char', text=key.lower())

    def commands(self):
        state = self.wait(lambda: (s if 'typing' in (s := self.state()) else None))
        if state['typing']:
            self.key(256)
            self.wait(lambda: not self.state().get('typing'))

    def choose(self, letter, label):
        self.commands()
        self.wait(lambda: (c if (c := self.control(letter)) and not c['locked'] else None))
        self.key(letter)
        state = self.wait(lambda: (s if (s := self.state()).get('list') else None))
        target = state['options'].index(label)
        for _ in range(abs(target - state['highlight'])):
            self.key(264 if target > state['highlight'] else 265)
        self.key(257)
        self.wait(lambda: not self.state().get('list'))

    def name(self, value):
        self.commands()
        self.key('N')
        self.ui('dev_char', text=value)
        self.key(257)
        self.wait(lambda: self.control('N')['label'] == value)

    def send(self, text):
        self.commands()
        self.key('T')
        self.ui('dev_char', text=text)
        self.wait(lambda: self.state().get('text') == text)
        self.key(257)

    def codex(self, model_label):
        self.choose('H', 'Codex')
        self.choose('M', model_label)
        self.choose('R', 'Low')
