# KaryaAI: project status

Everything a teammate needs to know: what we're building, what works, what's next and why we chose it.
Update this file with every piece of work, in the same commit.

**Last updated:** 25 Dec 2026, 2:10 PM IST

## Where we are

The first version of the server and the Android app is written. It runs on a real phone (OnePlus Nord CE5, Android 16)
with the real Sarvam API and real speech. **Only the alarm has been checked fully on that phone.** The other tasks are
checked on an emulator with a pretend Sarvam, and the real WhatsApp has not been tried. Tests: 68 for the server and 20
for the app, all passing.

**Next up:** try each of the other tasks on the phone, and fix what breaks.

## What we're building

KaryaAI is a voice agent for Android phones in Indian languages. There is one mic button. The user talks
normally, and the agent does one of three things:

- **Do:** carries out the task on the phone
- **Teach:** highlights each step on the user's own screen, so they do it themselves
- **Stop:** refuses when something looks risky, and says why

It's for everyone who finds phones hard or slow to use: students, shop owners, office workers, seniors.
The aim is an app people can really use, not only a demo.

### Features in the first version

1. **Screen tasks:** make text bigger, set an alarm, send a WhatsApp photo
2. **Find a photo** by describing it, in one folder
3. **Safety check** for a message or link shared to the app
4. **UPI practice** on our own dummy screen, clearly marked as practice

Only if time allows: reading a page aloud, study tests, form filling, official web steps, fact checks.
Not now: usage analysis, app suggestions, a PC version.

### Rules the app must never break

- Never enter a PIN, password or OTP, and never make a payment.
- Get a clear yes (by voice or the big Haan / Nahi buttons) before sending or deleting anything.
- Never call a link "safe". Say "khatra hai" or "confirm nahi hua".
- If it can't do something, say so and offer to explain. Never guess a tap.
- No real bank or app branding on the practice screen.
- The Sarvam key stays on the server. It never goes in the Android app or this public repo.

## How it works

| Step | What happens | Sarvam product |
|---|---|---|
| Listen | Speech becomes text and the language is detected | Saaras v4 |
| Think | The model picks one tool from a fixed list | Sarvam 105B |
| Decide | Do, teach or stop; the next thing to tap; signs of fraud; matching photos | Prism |
| Act | The phone does the task, or marks what to tap | none |
| See photos | Each camera photo is described once | Gemma 4 (Token Factory) |
| Speak | A short reply in the user's language | Bulbul v4 Flash |

The phone sends one request per step. The server answers with something to say and, if needed, one action. The phone
does it and reports back, and the reply is based on that report. Speech is made in the background and fetched
separately, so text appears without waiting for it.

**Teach mode:** 105B writes a short plan once. After that, each step is a Prism choice between the things that are
really on the screen. Below 50% we say "not sure" instead of guessing.

### Code

| File | Purpose |
|---|---|
| `server/karya/api.py` | What the phone calls. Sessions, limits, audio |
| `server/karya/agent.py` | One conversation: the safety rules and the yes/no confirmation |
| `server/karya/tools.py` | The tools the model can pick |
| `server/karya/guide.py`, `safety.py`, `photos.py` | Teach mode, message check, photo search |
| `server/karya/phrases.py` | Fixed spoken lines in 11 languages |
| `server/karya/sarvam.py`, `voices.py`, `config.py` | Calls to Sarvam, voices, settings |
| `server/voice_loop.py` | Talk or type to the agent from a laptop, without a phone |
| `server/tests/fake_server.py` | The server with a pretend Sarvam: no key, no credits |
| `android/.../Assistant.kt` | The app's side of one conversation |
| `android/.../screen/` | Reading the screen, the guide, the pen mark, the floating mic, and `Guard.kt` for private screens |
| `android/.../phone/` | Text size, alarm, apps, photos, WhatsApp |
| `android/.../ui/` | The screens. Colours and type are in `Theme.kt` |

**Design:** each colour has one job. Blue is KaryaAI, yellow is its voice and its pen, green is yes, red is danger.
The yellow pen line shows your voice, and becomes the loop around the thing to tap.

## Set up on your computer

See the README. To test one sentence again and again on a debug build:

```powershell
adb shell "am start -n app.karyaai/.MainActivity --es say 'text bada karo'"
```

While testing, don't use `uiautomator dump`: it disconnects accessibility services, including ours.

## To do

In build order. Each step should work before the next one starts.

- [x] Repo connected, `.env` ignored
- [x] Voice loop on the laptop with a simulated phone
- [ ] Run the loop with a real key: first typed, then spoken. Note the time each step takes
- [x] Run the app on the test phone
- [x] Server that the phone can call (FastAPI)
- [x] Android app: mic button, reading the screen, connection to the server
- [ ] Make text bigger by voice, with real speech (works from text on the emulator)
- [x] Haan / Nahi buttons and a stop button on the phone
- [x] Block password, PIN and OTP fields in code, before any tool can type
- [ ] Send a photo in the real WhatsApp (works with a stand-in app)
- [x] Teach mode: highlight each step on screen
- [ ] Find a photo by description, with real photos and the real model
- [ ] Tune the message check on real scam and ordinary messages
- [x] UPI practice screen
- [x] Third screen task: set an alarm
- [x] Onboarding: explain each permission, and that speech and screen text go to Sarvam's servers
- [ ] Test each task about 20 times on two phones. Goal: works 9 times out of 10
- [x] README with setup steps, listing only what works
- [ ] Demo video of the real app

### Known gaps in the current code

- Apart from setting an alarm, the prompts and thresholds are untested on the real models, so expect to tune them.
- Teach mode marked the wrong "Ringtone" on the OnePlus. After scrolling, the right row is now marked there. The step before it (asking the user to scroll) is fixed too, but the final build is not yet tried on that phone.
- 105B sometimes answers without picking a tool: 1 of 48 tries of "set an alarm for 6". We need to check that it never claims to have done something then.
- Android hides some switches (Wi-Fi, Airplane mode) from us. See the first open question.
- WhatsApp's screens differ between versions. The names of its buttons in `WhatsAppSender.kt` need checking on a phone.
- A contact saved in Hindi is not found when the name is searched in English letters.
- The fixed lines in `phrases.py` need a check by native speakers of each language.
- If the server can't be reached, the phone's own voice speaks. Some phones have no Hindi voice installed.
- Sessions are kept in memory, so restarting the server forgets the conversation.

## Decisions

| Date | Decision | Why |
|---|---|---|
| 24 Dec | App name is KaryaAI | Replaces the working name "Haan Bolo" |
| 24 Dec | Daksh builds the complete first version, then both of us debug, add features and refine | One person can move faster until it works end to end |
| 24 Dec | No day-by-day schedule | We build step by step, in the order above |
| 25 Dec | A laptop is the server for now. For the demo, a free Cloudflare Tunnel makes it reachable | No cost and no card. We move to a hosted server in India when real users need it |
| 25 Dec | If Prism fails, teach instead of doing | Showing steps is safer than acting unchecked |
| 25 Dec | Text size and alarms use Android directly, not taps through menus | It works the same on every brand, and we can check the result |
| 25 Dec | Teach mode never taps for the user | A wrong mark costs a second. A wrong tap can cost much more |
| 25 Dec | Prism picks the next step from what is on screen, not 105B | It can't invent a button, and it gives a probability we can act on |

**Fallback:** if Android won't run on the test phone, or the WhatsApp task can't be made reliable, we switch
early to **Sunao**. That's a mobile web page where a learner recites a photographed study page and hears
what they got right and missed.

## Open questions

- What does **#rules** on the Sarvam Discord say? Nobody has read it yet.
- **Should we declare the app an accessibility tool?** It would let us mark switches like Wi-Fi. But that label is meant for apps made for people with disabilities, and it turns off a protection that hides sensitive views. It is off for now.
- Which phones can we test on? We need two brands.
- What is our team name? Both of us must use the same one in progress updates.

## Hackathon

- **Runs** 12 AM IST 25 Dec to 12 AM IST 30 Dec. **We submit by 6 PM on 29 Dec.**
- **Track:** Stop Procrastinating. One track per submission.
- **Score:** judges' review 90%, leaderboard 10%.
- **Final submission:** details come on Discord before 30 Dec, with a team form 1 or 2 days before the end. The update form on the website is not the submission.
- **Links:** [hackathon page](https://www.sarvam.ai/year-end-hackathon), [FAQ](https://www.sarvam.ai/year-end-hackathon/faq), [Sarvam docs](https://docs.sarvam.ai/llms.txt)

| Leaderboard item | Points | Status |
|---|---|---|
| Progress updates | 25 | Not started |
| Three Sarvam products in the code | 30 | Four in the code, plus Gemma 4 on Token Factory, not pushed yet |
| Commits on five days (25 to 29 Dec) | 15 | 0 of 5 |
| Two social posts, tagging @SarvamAI and @SarvamForDevs with #SarvamYearEndHackathon | 20 | 0 of 2 |
| Feedback form | 10 | Not started |

## Known limits

- Google Play doesn't allow the accessibility API to power autonomous agents, so users install the APK directly.
- Some bank apps refuse to run while an accessibility service is on.
- Speech and screen text are processed on Sarvam's servers, not on the phone.
- iPhones aren't supported: apps there can't control other apps.

## Work log

Newest first.

### 25 Dec
- Teach mode marked the mute icon beside the ringtone volume, because it has the same name as the Ringtone row further down. The app now reports it as a mute button. More causes of wrong steps fixed: scrolling was recorded as tapping the marked item, the plan was always empty because 105B spent its whole token limit on reasoning, and the model never saw the screen's title, so it could pick Back on the right screen. Checked with the real model on screens recorded from the phone.
- Screen access: Android opens its general Accessibility page, where our switch is hard to find. The app now says where to tap, before and on that page.
- First run on a real phone, with real speech and the real Sarvam API. Fixed the first bug: the alarm was set, but KaryaAI said it wasn't. The phone has two clock apps, so Android asked which one to use, and we gave up after 3 seconds. Now we use the clock app the user already uses, wait if they have to choose, don't add the same alarm twice, and never say it failed when we only couldn't confirm it.
- Rewrote the README's setup as numbered steps for using the app on a phone, with fixes for common problems. Not yet followed on a real phone.
- Built the server for the phone, and the first version of the Android app: voice, floating mic, teach mode, text size, alarm, opening apps, WhatsApp photo, photo search, message check, UPI practice, onboarding and settings.
- Tried each task on an Android 16 emulator with a pretend Sarvam. Fixed what broke: a crash when screen access was switched off and on, the yes/no card vanishing after background noise, and a scroll arrow that pointed the wrong way.
- Built the laptop voice loop with four tools: text size, open app, send WhatsApp photo, explain steps.
- Added the safety rules: sending or risky actions wait for a clear yes, and anything unclear counts as no.
- Added 17 tests for the agent's safety rules and voices.

### 24 Dec
- Chose the name and the way we work, and connected the repo.
