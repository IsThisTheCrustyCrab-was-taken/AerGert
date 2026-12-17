# AerGert • Privacy is our business

Play **AerGert-1080p.mp4** in a video player. **AerGert-1080p.srt** contains optional English captions. The commercial is a fictional course parody. Its screens and data are simulated. No Android app or server connection is needed.

## Rebuild

Use Node 22, npm, FFmpeg with libx264, and a Chromium browser with WebGL 2. Run these commands from this folder.

```sh
npm ci
export CHROME="/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
npm run render
```

The render overwrites the MP4 and SRT. Open index.html after building for a real-time version. Click the canvas or press Space to play. To inspect specific frames after mixing, run `node render.mjs 3.5 9 25 45`. Look for the JPEGs under build/.

## Editing

* show.ts builds the characters and props in Three.js. The draw function stages each shot using the soundtrack clock in seconds. A separate 2D canvas draws the phone texture. Fredoka and DM Sans are bundled locally through npm.
* mix.mjs places the nine ElevenLabs takes, synthesizes the score and effects, and extracts a speech envelope for Michael's mouth. Karolina voices the announcer and notification. Bill voices Michael. The two brand mentions use German “Ärgert” (/ˈɛʁɡɐt/) from audio/aergert-de.mp3. AerGert-Air-Gert.mp4 preserves the previous pronunciation for comparison. The disclaimer plays at 1.39×.
* captions.txt holds the timed script. Run `node captions.mjs` to update the sidecar separately.
* render.mjs drives Chromium one frame at a time and pipes the pictures to FFmpeg at 1920×1080 and 24 fps. No voice generation or paid services run during a rebuild.
* icon.png is a copy of the project's drawable-nodpi/aergert.png.
