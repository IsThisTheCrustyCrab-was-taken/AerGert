# AerGert · Nine-minute midterm

Open [index.html](index.html) in desktop Chrome. Keep the two PNGs named android and remote and the 1080p commercial beside it. The deck displays windows locally. It does not connect to the project API.

## Before the room sees the screen

Use test devices and synthetic examples in a controlled environment. Prepare the fictional fridge, a harmless app with no personal content, a sample usage history and the Bad Apple map demo. Check audio separately. Avoid showing unrelated notifications, bystanders’ data or credentials.

Mirror each phone in its own window. Press **A** to choose Android and **I** to choose iPhone. Use the Window tab for each. If Chrome asks for macOS screen recording permission, complete that before rehearsal. Press **End** to check that both windows are moving beside the token table, then **Home**. The first public view of the phones is slide 6.

- **R** starts or clears the visible rehearsal clock. Start on slide 1. Red means the next transition is due. Only the ad advances automatically.
- **F** toggles fullscreen. Arrows or Page Up and Page Down navigate. Space pauses or resumes the ad. Its menu includes English captions.
- **D** enlarges both phones after the ad. Press again to return. **T** toggles the fallback without mirrors. **X** releases both windows after the finale. **?** shows controls.
- The mirrors stay connected while the diagrams occupy the full canvas. If a live result lags, use the example in the script and keep the handoff time.

## Opening · 0:00–2:24

**1 · 0:00–0:12 · Cover**

“Imagine the solid line is your journey home. The dotted line is a Bluetooth tracker. How long before you’d want your phone to tell you?”

**2 · 0:12–0:40 · AirGuard**

“On a crowded platform, an unfamiliar AirTag is ordinary. On campus, the same tag turns up again. By the time you get home, you might have a question. AirGuard periodically scans for trackers and looks for patterns across sightings. It can warn you and show where it encountered a device.” Trace the three stops. They illustrate the idea, not a fixed alert threshold.

**3 · 0:40–0:50 · Pitch**

“We took this open-source app and asked a very serious engineering question.” Pause. “Wouldn’t it be nice if it did none of that?”

**4 · 0:50–1:54 · Ad**

Let the full 64 seconds play. The ad uses simulated screens. The deck advances after the horn.

**5 · 1:54–2:24 · Permissions**

“Back to the Android build. AirGuard already asks for an exception to battery optimization so it can keep scanning. Our fork adds something different. Why would spotting an AirTag require knowing when you used Instagram?” Give the room a beat. “Usage access is a separate Android setting, and our onboarding requires it. First, David will show what happened to the original warnings.”

## David · 2:24–4:04

**6 · 2:24–2:54 · Cold launch**

Show the modified app’s notice on the test phone. “This warning is genuine. We added a CTF dialog for test devices. It appears once per app process, so switching away and back won’t necessarily bring it up again. Now imagine the same app warning you that a Samsung fridge followed you to campus.”

**7 · 2:54–3:34 · Architecture**

“Two things changed. First, the history can contain fictional sightings alongside real ones. We call them phantoms. Second, what the owner sees is selective. The device list and map show only the server’s phantoms. The app’s own tracking warnings also apply only to phantoms. That makes both kinds of error possible. You can receive a warning about something imaginary, and a real tracker can go unreported.”

David introduced phantom observations and warning behavior. Bennet connected server choices to the visible list. These claims concern Ärgert’s own alerts.

**8 · 3:34–4:04 · Fridge demo**

Point out the prepared fictional fridge in both views. “Hands up if you brought a fridge.” Pause. “We have two screens agreeing on one fridge. Are those two independent observations?” Both reflect the same source. If the scan view is late, ask the question anyway. “Bennet, what did the phone actually hear?”

## Bennet · 4:04–5:30

**9 · 4:04–4:42 · Bluetooth capture**

“AirGuard’s background scan worker looks for trackers. Our fork adds a separate foreground service called CaptureService. It keeps capture sessions in CaptureDatabase, separate from the detector’s AppDatabase. Background workers process completed sessions. The live view also shows recent observations.” Point to one synthetic sighting. “The filters include selected manufacturers and services. We can’t count everyone in a room from this. Even the location fix belongs to the scanning phone.”

**10 · 4:42–5:30 · Address rotation**

“Address A disappears. After a gap, B appears. How many physical devices did we see?” Take a vote. “One explanation is address rotation. Another is that someone left and someone else arrived with a similar product. Even a matching manufacturer and apparently similar proximity don’t settle that question. We sampled more often to reduce gaps, but we can still merge two devices by mistake or split one into two. With labelled test devices we could measure both errors separately.” Hand off with “Emirhan had a related question. When do two observations count as one visit?”

## Emirhan · 5:30–6:58

**11 · 5:30–6:10 · Usage demo**

Leave Ärgert on the Android test phone. Open a harmless app such as Calculator, use it for several seconds, then leave it and return to Ärgert. Bennet shows the test phone’s usage timeline on iPhone. “Look for the app name and duration. Could you tell what I calculated? Could you tell when I stopped?” If the new session is late, use the prepared example. “That distinction explains the Instagram joke.”

**12 · 6:10–6:58 · Session semantics**

“AppUsageLiveService keeps the usage timeline current. AppUsageTracker interprets foreground events. A brief interruption can be a transition inside one app. In the first example it returns after one second, so we count one session. At three seconds we count two. What about exactly two?” Pause. “That still counts as one. The timestamp comes from an event, but where we draw the boundary is our design choice. AppUsageUploadWorker handles retries. Bennet will show how the server avoids double-counting a repeated day.”

## Bennet · 6:58–8:15

**13 · 6:58–7:40 · The round trip**

Follow the upper arrows. “The project API groups observations by phone. Suppose the first version of today’s usage shows two minutes, then a later version shows five. The answer is five. The newer snapshot replaces the earlier day. Sending an identical snapshot again leaves the total unchanged. That’s idempotence.” Follow the lower arrows. “AerGerer, the one doing the annoying, also gets a say in what comes back. Michael’s notification and the imaginary fridge came from the other side of this diagram.”

**14 · 7:40–8:15 · Trust boundary**

“Our demo exposes the API through Tailscale Funnel. We used one shared key. What does presenting it prove? Someone has the key. It doesn’t establish whether they should be able to read a phone’s activity or send it a message. We’d want separate identities and permissions for each role.” Point back to the two screens. “The operator can see evidence that the owner can’t, and can influence the owner’s warnings.”

## Team · 8:15–9:00

**15 · 8:15–9:00 · Tokens and Bad Apple**

Leave both streams up. Cue the prepared Bad Apple map demo while the totals are visible. “Across the three repositories we counted about 20.9 million tokens. Roughly 17.6 million went in and 3.3 million came out. Emirhan’s figure covers his PC. We also spent some of that effort answering a question nobody asked. Can a tracker map play Bad Apple?” Allow 15–20 seconds for the gag. Finish with “If we can put a music video on the map, what would it take to convince you that a dot on it is real?” Stop sharing with **X** after the close.

## Source notes

- [MidTerms Slides](https://app.notion.com/p/437960c5012d809a8aced6f6f4e27787) supplies the order, icons, deployment description, increased sampling frequency, demo plan and token counts. The team confirmed input then output. The closing slide sums five rows. The server and iPhone rows are repository totals. No separate CSV numbers were added.
- Slides 1–5 use the [project README](../README.md), AirGuard 3.1.3 at d515c53, the Android onboarding changes through 1fd4b2e and the supplied commercial. The journey is illustrative.
- Slides 6–8 use d3e7337, 7629659, 8b0759a, 467657b and 59e06fe. The smart fridge is a fictional example in the [API specification](../docs/api/capture-upload-api.yaml).
- Slides 9–10 use 5658cc2, 40547c2 and [capture evaluation](../docs/capture-evaluation.md). The address sequence is illustrative. No identification accuracy is claimed.
- Slides 11–12 use 4fc506a, d21280e, 3b553ac and b9580a2. The two-second boundary comes from AppUsageTracker. The timelines illustrate a return to the same app.
- Slides 13–15 use [API documentation](../docs/api/README.md) at 80639ac, the companion’s usage, map and control views, and Android commits a29018e, d0f7078 and c42be39. The deployment description comes from the team. No live server access is needed for the deck itself.
