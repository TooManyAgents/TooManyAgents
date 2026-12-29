# Third-party software

Once the player agrees, the mod downloads [BB](https://github.com/get-bb/bb) (MIT) and its npm dependencies from npm,
[Node.js](https://nodejs.org) (MIT, with the licences of what it includes in its `LICENSE`) from nodejs.org, and for screens
[jcefmaven](https://github.com/jcefmaven/jcefmaven)'s build of JCEF and Chromium (BSD-3-Clause, with Chromium's own notices) from Maven Central,
each unmodified, pinned and with its own licence files. The JAR bundles CommonMark Java (BSD-2-Clause), the autolink library (MIT),
TwelveMonkeys ImageIO (BSD-3-Clause), [Concentus](https://github.com/lostromb/concentus) (BSD-3-Clause, [notice](../src/main/resources/META-INF/licenses/concentus.txt)),
[webrtc-java](https://github.com/devopvoid/webrtc-java) (Apache-2.0, with its own notices),
the weights of [Silero VAD 6.3](https://github.com/snakers4/silero-vad) (MIT, [notice](../src/main/resources/META-INF/licenses/silero-vad.txt)), and [Pixel Code 2.2](https://github.com/qwerasd205/PixelCode/tree/v2.2) (OFL-1.1).
webrtc-java's native library, for echo cancellation, is downloaded from Maven Central, or Google's mirror of it, the first time the player talks out loud.
Terminal screens use xterm.js and its fit addon (MIT), with license notices in the bundled assets.
The plugin's diagram worker bundles Pele (MIT), resvg
(MPL-2.0) and Inter (OFL-1.1); notices are in its `dist/diagram` directory.

The camera's [license notices](../src/main/resources/META-INF/licenses/camera.txt) cover BlueMap and flow-math.
