# KaryaAI: project status

Everything a teammate needs to know: what we're building, what works, what's next and why we chose it.
Update this file with every piece of work, in the same commit.

**Last updated** 29 Dec 2026

## Where we are

The [README](README.md) documents the Android client, Python server, and Sarvam integration. It includes diagrams of the system and screen task lifecycle, setup instructions, the API reference, and data handling details.

**Guided forms** run on the page the user has open. The floating keyboard offers Fill form and Explain screen. Android keeps a list of verified and skipped field names for the current task. The server selects a visible required text box, checks the question or edit with Prism, and offers Explain and Skip. The user can also name a single field. Before overwriting a value, KaryaAI asks for confirmation. It leaves submission and unsupported controls to the user.

The operator verifies that the target still matches the capture before acting and reads back each edit. It tries direct text entry on form controls so the keyboard does not hide the next field. A successful action with a null return value used to run twice when the overlay was present. The operator now runs it once. Form step diagnostics retain status and timing without the answer or model transcript.

On 28 Dec the Android emulator and live Sarvam service were tested with synthetic data in a WebView and native Android fields. The WebView test filled First name, Last name and a City below the fold, left Nickname blank and stopped for review. Native tests covered a confirmed correction and a skip. A separate synthetic audio test recognized Bob and selected the matching field. All 384 server tests and 88 Android unit tests passed. The previous single-field build worked on a Redmi with a Google Form. The new guided flow still needs a physical phone test.

The first version of the server and the Android app is written. It runs on a real phone (OnePlus Nord CE5, Android 16)
with the real Sarvam API and real speech. Checked on that phone: the alarm (by
speech), and from typed text: text size, opening an app, and opening the message check and UPI practice.
Photo search and the real WhatsApp have not been tried there.

Speech has now been checked in all 11 languages, with sentences spoken by Bulbul. People's own voices still have to be tried.

KaryaAI can now also do tasks in other apps: it reads the whole screen, takes one step at a time, checks the result, and
asks when a choice or a permission is the user's. This works on an emulator with the real models and typed text. On the
real phone one task has been tried so far, from typed text: it found the free storage in Settings. Spoken answers during a
task have not been tried yet.

The app is now a chat: the user can talk or type, and the conversation stays on screen. The new design was mostly
tried on the emulator. Lessons that marked each button on the screen were removed on 27 Dec, because they were not
reliable enough outside Settings. "How do I...?" now gets a short answer in words and an offer to do it.

Since 26 Dec it also explains and reads out pages, asks study questions, fills in forms, opens official websites from a
fixed list, looks up claims, holds items down, and speaks 11 languages on its own screens. All of that has only been tried
on the emulator, and some of it not even there: see the to-do list.

New on 27 Dec: KaryaAI is now a small character with a face, and it looks after the user: water, rest from the screen, bedtime,
a daily time limit for an app, and focus time. All of it can be asked for by voice or set on one page. Tried on the emulator only,
from typed text. Tests: 378 for the server and 80 for the app, all passing.

The server can also run on Render's free plan, without a laptop (`render.yaml`, steps in the README). It is live since 29 Dec and answered from a laptop, but has not been tried from a phone yet. The address is not in this public file: ask Daksh.

The phone no longer needs a cable: `server/share.ps1` starts everything and shows a code, and the app connects by taking a photo of it.

Tasks in other apps were tried on a real OnePlus on 27 Dec, from typed text: WhatsApp's pages, YouTube, storage, battery and dark mode.

**Next up:** the same by voice, sending a message on the real phone, a phone of another maker, then the new features.

## What we're building

KaryaAI is a voice and chat agent for Android phones in Indian languages. The user talks or types
normally, and the agent does one of three things:

- **Do:** carries out the task on the phone
- **Explain:** says in a few words how it is done, and offers to do it
- **Stop:** refuses when something looks risky, and says why

It's for everyone who finds phones hard or slow to use: students, shop owners, office workers, seniors.
The aim is an app people can really use, not only a demo.

### Features in the first version

1. **Screen tasks:** make text bigger, set an alarm, send a WhatsApp photo, and other tasks inside apps, step by step
2. **Find a photo** by describing it, or by when it was taken, in all folders
3. **Safety check** for a message or link shared to the app
4. **UPI practice** on our own dummy screen, clearly marked as practice

Added after that: reading a page aloud, study tests, form filling, official web steps, fact checks, looking after the user.
Not now: app suggestions, a PC version.

### Rules the app must never break

- Never enter a PIN, password or OTP, and never make a payment.
- Get a clear yes (by voice or the big Haan / Nahi buttons) before sending or deleting anything.
- Never call a link "safe". Say "khatra hai" or "confirm nahi hua".
- If it can't do something, say so and offer to explain. Never guess a tap.
- No real bank or app branding on the practice screen.
- Never send the user's photos to a server. Searching them happens on the phone.
- Never send which apps the user opens, or for how long, to a server. No reminder is on until the user turns it on.
- The Sarvam key stays on the server. It never goes in the Android app or this public repo.

## How it works

| Step | What happens | Sarvam product |
|---|---|---|
| Listen | Speech becomes text and the language is detected | Saaras v4 |
| Think | The model picks one tool from a fixed list | Sarvam 105B |
| Decide | Do, explain or stop; checking each step; what is only background talk; signs of fraud | Prism |
| Act | The phone does the task | none |
| Find photos | A model inside the app compares each photo with the words, on the phone | none (SigLIP, open source) |
| Speak | A short reply in the user's language | Bulbul v4 Flash |

The phone sends one request per step. The server answers with something to say and, if needed, one action. The phone
does it and reports back, and the reply is based on that report. Speech is made in the background and fetched
separately, so text appears without waiting for it.

**Interrupting:** while a task runs, only the small character is on screen. For someone who talks, the mic stays on meanwhile, and the
task does not wait for what is heard. Prism decides whether it means stop, something else instead, one more step for afterwards, or
nothing (noise, a TV, people talking to each other). If Prism is not sure enough, the task just goes on. A tap on the character makes the
task wait before its next step, to say or type something. After a question that KaryaAI asked aloud, talk that was not meant for it is ignored too.

**Step by step:** after a task or an answer, KaryaAI stays for 30 seconds: only the character, not at the edge, with its mic sign filled.
The next step needs no tap. "That's all", locking the phone or opening a payment app ends it. The mic also goes off while the phone plays
music or a video, during a call, while another app records, after four things that were not meant for KaryaAI, and always for someone who
types. "Keep listening during and after a task" in Settings turns both off. Short sounds are not sent anywhere; speech goes to our server
to be turned into text, also if it turns out not to be for us.

**Photo search:** 105B turns the request into a few English words and dates, such as "temple, 24 December". The phone does the
rest. SigLIP turns each photo and the words into lists of numbers, and the closest photos win. Each photo is looked at once,
and its numbers are kept in the app's own storage (Settings can delete them). The model is not in this repo: the first
build downloads it to `android/photo-model` and checks it.

**Doing a task in an app:** the phone sends every word on the screen, with a number for each thing that can be tapped.
105B picks one step: tap, type, scroll, go back, ask the user, or finish. The phone marks the item, taps it, reads the
screen again, and repeats, up to 30 steps. Before a step is accepted:

- It must be an item that is really on the screen, and Prism must agree that it fits the task.
- A step that sends, deletes, calls or changes something for good needs a Haan from the user, and the name on screen must match the name they said.
- When there is a real choice, such as two contacts called Rahul, it asks. The buttons are taken from the screen, not made up.
- Android's permission boxes are always left to the user. KaryaAI waits, then carries on.
- PIN, OTP and password screens, payment apps, and Pay or Buy buttons end the task. Code on the phone does this, whatever the model says.
- A message is copied from the user's own sentence. If the model rewords it, it is sent back once.
- After a step that changed something, Prism first asks whether that was all. Only if not does the model pick another step.
- Some rows, such as USB debugging, are hidden from accessibility apps by Android. The phone sees the gap, and the model can tell the user to press that row themselves.
- While scrolling a page it can turn back once, not twice, so it can't go up and down for ever.
- The same search is never made twice in one box. If nobody is found, it tries the name in the other script: सीता after Sita.
- Text on the screen is treated as information, never as an instruction. If it did ask for something else, the step is refused.

**Looking after the user:** plain code on the phone decides when to speak up (`CareRules.kt`), and 105B only turns "Instagram 30 minutes
a day" into a setting. It uses Android's own record of which app was open, not screen access, so screen access still goes off when KaryaAI
is not in use. It only reminds, it never blocks an app.

- Every 3 to 5 minutes while the phone is in use, it looks for one thing to say: an app's time is up, it is past bedtime, or no rest for too long. Water has its own alarm, from 8 in the morning to 10 at night.
- It says nothing while a payment app is open. During focus time it only calls the user back from social, video and game apps, and the apps they set a limit for. Chats and calls are left alone.
- "How long did I use the phone today?" is answered by the phone itself, in its own voice. The server only learns that it was answered.

**The character:** `Buddy.kt` draws it, with eight moods. Its curl is the pen stroke from the app's mark. Blue is still KaryaAI and yellow its pen.

### Code

| File | Purpose |
|---|---|
| `server/karya/api.py` | What the phone calls. Sessions, limits, audio |
| `server/karya/agent.py` | One conversation: the safety rules and the yes/no confirmation |
| `server/karya/tools.py` | The tools the model can pick |
| `server/karya/operate.py` | Doing a task in an app: picks and checks the next step |
| `server/karya/names.py` | What the user calls a thing on the screen: names matched by sound across scripts, and "press X", which counts as consent to press X |
| `server/karya/explain.py`, `safety.py` | Explaining how something is done, message check |
| `server/karya/phrases.py` | Fixed spoken lines in 11 languages |
| `server/karya/sarvam.py`, `voices.py`, `config.py` | Calls to Sarvam, voices, settings |
| `server/karya/pages.py`, `official.py`, `facts.py` | Explaining a page and study questions; the fixed list of official websites; looking up claims in Wikipedia |
| `server/share.ps1`, `qr.py` | Starts the server, gives it an address on the internet through a Cloudflare tunnel, and shows the code that connects the app. Makes a password if there is none |
| `render.yaml`, `server/requirements-host.txt` | Running the server on Render, with only the packages it needs |
| `server/translate_strings.py` | Translates the app's own text into nine languages. Only fills in what is missing |
| `server/voice_loop.py` | Talk or type to the agent from a laptop, without a phone |
| `server/evals/` | Checks tool choice, the next step on 80 screens, where a request starts when an app is open, the scam check, speech in 11 languages, and which photo is meant, all on the real models. Spends credits, except `photos`, which runs the app's photo model on 38 real photos: `cd server`, then `python -m evals.run`. Run one part at a time, or Sarvam's rate limit gets in the way |
| `server/tests/fake_server.py` | The server with a pretend Sarvam: no key, no credits |
| `android/.../Assistant.kt` | The app's side of one conversation |
| `android/.../Conversation.kt` | What the chat shows: messages, replies, tasks and their steps |
| `android/.../screen/` | Reading the screen, doing tasks (`Operator.kt`), the mark on what it taps, the floating character, and `Guard.kt` for private screens |
| `android/.../care/` | Looking after the user: the rules, Android's record of app use, reminders, focus time |
| `android/.../phone/` | Text size, alarm, apps, pages of Android's settings (`SettingsPages.kt`), WhatsApp, reading a page (`PageReader.kt`), and photo search (`PhotoFinder.kt`, `PhotoModel.kt`) |
| `android/.../ui/` | The screens. Colours and type are in `Theme.kt` |

**Payments, PINs and OTPs:** the refusal is a fixed line in each language, not written by the model. Besides the do / teach / stop
check, Prism looks at the user's own words when the model used no tool or picked the practice screen.

**Talking and typing:** if the user talks, KaryaAI talks back and listens for the answer. If they type, it answers in text,
the mic stays off and no speech is made, which saves credits. "Speak every reply" in Settings changes that. Typed replies
follow the script the user typed in; English letters follow the app's language, except that Hindi words in an app set to English are answered in Hindi.

**Design:** a plain chat page, with a text box at the bottom. Its round button is the mic, then send once there is text, and stop while
KaryaAI works. Tasks in other apps show their steps in the chat. Each colour has one job: blue is KaryaAI, yellow is
the pen that marks what to tap, green is yes, red is danger.

## Set up on your computer

See the README. To test one sentence again and again on a debug build:

```powershell
adb shell "am start -n app.karyaai/.MainActivity --es say 'text bada karo'"
```

If another app is in front, this does the same without leaving it, and the second one writes what KaryaAI can read on the screen to the log:

```powershell
adb shell "am broadcast -n app.karyaai/.SayReceiver --es say 'delete this note'"
adb shell "am broadcast -n app.karyaai/.SayReceiver --ez screen true"; adb logcat -d -s KaryaScreen
```

While testing, don't use `uiautomator dump`: it disconnects accessibility services, including ours.

## To do

In build order. Each step should work before the next one starts.

- [x] Repo connected, `.env` ignored
- [x] Voice loop on the laptop with a simulated phone
- [x] Run the loop with a real key, typed and spoken. From speech to a decision takes about half a second: speech to text 0.25 s, 105B 0.2 s, Prism 0.1 s
- [x] Check speech in all 11 languages with made voices, also with noise behind them
- [ ] The same with people's own voices, for the languages we can find speakers of
- [x] Run the app on the test phone
- [x] Server that the phone can call (FastAPI)
- [x] Android app: mic button, reading the screen, connection to the server
- [ ] Make text bigger by voice, with real speech (works from text on the emulator)
- [x] Haan / Nahi buttons and a stop button on the phone
- [x] Block password, PIN and OTP fields in code, before any tool can type
- [ ] Send a photo in the real WhatsApp (works with a stand-in app)
- [x] ~~Teach mode: highlight each step on screen~~ Removed on 27 Dec, see the decisions
- [x] Do tasks in other apps: read the whole screen, step by step, asking when needed (emulator, typed text)
- [ ] The same on the real phone, by voice, and in the real WhatsApp
- [x] Photo search on the phone itself, with 38 freely licensed photos (emulator)
- [ ] Photo search on the real phone, with the user's own photos (runs; how well it finds them is still to be judged)
- [x] Tune the message check on example scam and ordinary messages (42 of 42 right). Real forwarded messages are still worth adding
- [x] Measure tool choice on the real models (76 of 76 right in the last two runs)
- [x] UPI practice screen
- [x] Third screen task: set an alarm
- [x] Onboarding: explain each permission, and that speech and screen text go to Sarvam's servers
- [ ] Test each task about 20 times on two phones. Goal: works 9 times out of 10
- [x] README with setup steps, listing only what works
- [x] Settings for hosting the server on Render
- [x] Server live on Render
- [ ] The server on Render, tried from the real phone
- [x] Chat screen: type or talk, in the app and in the floating panel
- [ ] Try the new design on the real phone, by voice and by typing
- [x] Read a page from a photo, pasted text or the screen, and explain it (emulator)
- [x] Reading a page aloud and checking typed study answers (emulator)
- [ ] Spoken study answers, and both of these on a phone
- [x] Fill in a form box by box, without pressing the last button (emulator, our own test form)
- [x] Ask for an explanation, correct an earlier visible answer with confirmation, skip a question and review the counts
- [ ] Test the latest guided flow with voice on a physical phone and a live Google Form
- [x] Hold an item down for its menu (emulator)
- [x] Swipe sideways and drag an icon into a folder (emulator's home screen)
- [x] Turn Bluetooth on or off (emulator). Wi-Fi stays with the user on Android 16
- [ ] Check each official address in a browser. Not opened yet: myaadhaar.uidai.gov.in, uidai.gov.in and irctc.co.in
- [ ] Fact checks with real searches: needs `WIKIPEDIA_CONTACT` in `.env`
- [x] The app's own text in 11 languages
- [ ] Native speakers check the nine translated languages and `phrases.py`
- [x] The chat is still there after the app is closed
- [x] A character with a face, on the home screen, over other apps and in reminders (emulator)
- [x] Focus time, and calling back from a distracting app (emulator, typed text)
- [ ] All reminders on the OnePlus for a whole day: it may stop apps in the background, and then no reminder comes
- [ ] Ask for reminders, limits and focus by voice on a phone
- [x] Use the app over the internet, without a cable (emulator, through a real tunnel)
- [ ] The same on a real phone, on mobile data
- [x] The release version starts, answers a request, and has no test entry points (emulator)
- [ ] Install the release version on someone else's phone
- [ ] Demo video of the real app

### Known gaps in the current code

- The speech check uses made voices, which are clearer than people. With noise, one Odia sentence was once heard as Gujarati, though the action was still right.
- Photo search: in 48 test searches the first photo was right in 31 of the 33 that had a match. 37 were exactly right; the others missed a photo or added a wrong one. It is weak on documents: "passport" found other papers. It cannot tell people apart by name. Before sending, the user sees the photo.
- Each photo has to be looked at once: 86 ms a photo on the OnePlus, so about 5 minutes for 3,600. This starts by itself once photos are allowed, camera photos first, and goes on while the phone charges (that part is not tested yet). Searches work meanwhile, with what has been looked at so far. A search by date alone never has to wait. A lighter model (CLIP B/32) was clearly worse: 26 of 33 first results right, against 31. SigLIP 2 with larger patches was good only in a version that is slower on this phone.
- How something is done is explained from what the model knows, not from the user's own phone, so a menu name can be wrong. It says that names can differ.
- Listening in other apps needs screen access. Android 13 and later can block that switch for apps installed outside a store, until the user allows restricted settings on the app info page. The app now explains this on its main screen.
- The phone's own voice, used when our speech cannot be fetched, may not match the chosen one.
- While music or a video plays, KaryaAI does not listen by itself, because it would mostly hear the phone. A tap still works.
- Listening during and after a task was tried on the emulator with made voices put into the mic signal, not yet with people in a noisy room. As text, 55 of 59 sentences were judged right on the real models; no background talk was taken for a request. Of the four others, three did nothing and one correction became a next step.
- If someone else's words run into the user's own without a pause, both are taken as one request.
- Listening uses credits: each thing that is heard costs a speech-to-text call and a Prism call.
- The new voices were chosen by how lively they measure and checked by turning them back into text. Nobody has compared them by ear yet.
- Tasks in apps: on the 59 test screens the next step was right 57 or 58 times in the last runs. The one that fails most looks for a contact in the other script. Spoken yes and no were understood 110 times out of 110 with made voices, but not yet in a task on a phone.
- Tasks in apps are slow. A step that is plain to see now takes about 1 second, and the others about 3, because the model thinks first and then the step is checked.
- It can't use things drawn as a picture with no text (games, some camera controls).
- While it does a task, all the words on the screen go to Sarvam. Text already typed in boxes is left out, and numbers that look like card numbers or codes are hidden.
- 105B sometimes says it did something without using a tool. Prism now catches this, and the model must then use the tool or say it failed. If Prism is down, the reply is not checked.
- Sarvam limits requests per minute. Too many at once and a turn fails with "something went wrong".
- Android 16 hides some switches (Wi-Fi, Airplane mode) from us: the row is missing from what we can read. KaryaAI opens the page and asks the user to tap. See the open question about accessibility tools.
- WhatsApp's own share list could show one person twice (recent and all). KaryaAI would then stop as if there were two people with one name. To be checked on the real WhatsApp.
- A photo of a page is read in English and Devanagari only. One letter in our test page was read wrong.
- WhatsApp's screens differ between versions. The names of its buttons in `WhatsAppSender.kt` need checking on a phone.
- Names in the other script are found if the model spells them the way they were saved. For a full name in English letters it sometimes gives no second spelling.
- The fixed lines in `phrases.py` need a check by native speakers of each language.
- If the server can't be reached, the phone's own voice speaks. Some phones have no Hindi voice installed.
- Reminders depend on Android waking the app. An app's time limit can be noticed up to about 5 minutes late, and a phone maker's battery saver can stop reminders until KaryaAI is opened again.
- In Hindi it still sometimes calls the user a man or a woman, about 3 replies in 18 in our check. The prompt forbids it, and code does not catch it.
- Focus time decides what distracts from Android's own app categories and a short list. It cannot tell a lesson on YouTube from other videos.
- Sessions are kept in memory, so restarting the server forgets the conversation. The chat on screen is saved on the phone.

## Decisions

| Date | Decision | Why |
|---|---|---|
| 24 Dec | App name is KaryaAI | Replaces the working name "Haan Bolo" |
| 24 Dec | Daksh builds the complete first version, then both of us debug, add features and refine | One person can move faster until it works end to end |
| 24 Dec | No day-by-day schedule | We build step by step, in the order above |
| 25 Dec | Chat as well as voice, with a plain look like other assistants. Before, there was only a mic button | People can't always talk aloud, and a chat shows what was said and done |
| 25 Dec | Typed messages get text replies without speech | It is what people expect, and it saves credits |
| 25 Dec | A laptop is the server for now. For the demo, a free Cloudflare Tunnel makes it reachable | No cost and no card. We move to a hosted server in India when real users need it |
| 25 Dec | If Prism fails, teach instead of doing | Showing steps is safer than acting unchecked |
| 25 Dec | Text size and alarms use Android directly, not taps through menus | It works the same on every brand, and we can check the result |
| 25 Dec | Teach mode scrolls by itself but never taps for the user | Scrolling changes nothing, and asking for it was tiring. A wrong tap can cost much more than a wrong mark |
| 25 Dec | When asked to do a task, KaryaAI may now tap inside any app except payment apps, one checked step at a time | Before, it could only do a few fixed tasks and explain the rest. Lasting steps still need a Haan |
| 25 Dec | 105B with thinking picks the steps in a task, and Prism checks them | One needs the whole screen and a plan. The other gives a probability we can act on |
| 25 Dec | We never tap Allow on Android's permission boxes | That is the user's decision, and Android hides those boxes from us anyway |
| 25 Dec | Use `sarvam-105b-conversations`, not `sarvam-105b` | The thinking model used up its token limit and gave no answer to 8 of 40 requests. This one answered all of them, about 3 times faster |
| 25 Dec | A close call between doing and teaching is judged again, from the user's words alone | The details of the action could turn "how do I set an alarm?" into setting one |
| 25 Dec | A fair chance that a request is a payment is enough to refuse it | A Paytm recharge once passed the first check. Payments score 0.37 or more on our examples, other requests 0.06 or less |
| 25 Dec | In teach mode too, 105B with thinking picks the step and Prism checks it. This replaces Prism choosing alone from a plan written at the start | The plan came from memory and was sometimes nonsense, mostly for questions in Hindi. The old way got 11 of 18 lessons right |

| 26 Dec | No question to confirm what was heard, and Do or Teach is only an override | Checking every sentence made each task slower, and steps that last ask anyway. With Do always chosen, nobody was taught unless they pressed a button |
| 26 Dec | Screen access goes off when KaryaAI is not in use, and when a payment app opens | Users don't want it running when they are not using it, and payment apps can refuse to work beside it. The cost: Android makes the user turn it on again each time |
| 27 Dec | KaryaAI is a small character that also looks after the user | A face is friendlier than a mic button, shows what it is doing without words, and people take a reminder from it better. It also fits our track, Stop Procrastinating |
| 27 Dec | Reminders use Android's record of app use, not screen access | Screen access stays off when KaryaAI is not in use, as decided on 26 Dec. The cost: one more permission to turn on |
| 27 Dec | It reminds and never blocks an app | The choice stays with the user, and blocking would need screen access all day |
| 27 Dec | The app takes its server only from a photo of our own code, taken inside the app, and only over HTTPS | A link that could do this from outside would let a stranger point someone's phone at another server |
| 27 Dec | The end of a focus session uses an exact alarm | An ordinary one may come many minutes late with the screen off. Android grants this without asking the user |
| 27 Dec | Lessons on the screen are removed. "How do I...?" is answered in words, with an offer to do it | They had to work on every phone and app, or go. On the emulator a Clock lesson pointed at the wrong things and still said it was finished |
| 27 Dec | The floating panel closes as soon as the user has said what they want, and the character hides half behind the edge when it is done | It covered the app the user was looking at |
| 27 Dec | It listens while it works and for 30 seconds afterwards, for someone who talks. This replaces "the mic is off while it works" from earlier that day | People give a task step by step, not in one go. Noise still changes nothing, because the task never waits for what is heard and goes on when in doubt |
| 27 Dec | The user chooses a woman's or a man's voice. With it change the fixed sentences, the model's instructions and the texts on screen | In Hindi, Marathi, Gujarati and Punjabi the verbs show who speaks. The texts for a man are in `values-*-rXM`, a made-up region, and hold only what differs |
| 27 Dec | The model decides every step in other apps. Rules in the code for certain phrases ("scroll down", "press X", which settings page) are gone. The code gives it facts, and Prism checks its choice in general questions: is this all, is it about the open app, does this tool do what they asked. A choice that fails goes back to the model with the reason | People can ask for anything, and we cannot write or test a rule for each. On 32 requests made with an app open, 23 were right with the rules and 31 or 32 are without them. Two exceptions are left: the offline routes for a few exact English commands, and two checks for form fields |
| 27 Dec | After a task it does not ask "what next?" | It is listening anyway, and a question keeps the panel open over the app |
| 27 Dec | It talks like a friend, with Sarvam's "companion" voices, and still says "aap" | The customer care voice and wording felt formal. Punjabi and Tamil had a man's voice although KaryaAI speaks as a woman |
| 27 Dec | Screen access stays on by default. This replaces "only while in use" from 26 Dec, which is now a choice in Settings | Android lets no app turn its own access on, so people were sent to Android's settings again and again. It still goes off for payment apps |
| 27 Dec | "Turn on" opens the list that has KaryaAI in it, not the start of the accessibility settings. The standard Android page is used on every phone; OnePlus, Oppo, Realme and Samsung have a page that saves a step | Android keeps the page with our own switch for system apps. This is the closest an ordinary app can get |
| 29 Dec | The server moves to Render's free plan, in Singapore. The laptop with a tunnel is the backup | It costs nothing and no laptop has to stay on. AWS Amplify runs only Node.js, so it can't run our server. Render has no region in India |
| 29 Dec | A hosted server keeps no task logs (`KEEP_LOGS=no`) | They hold words from people's screens, and other people will use that server |
| 25 Dec | The refusal of a payment is a fixed line, and Prism also checks requests where no tool was used | When asked to send ₹500, the model asked "shall I open WhatsApp or GPay?" in Tamil and opened the practice screen in Kannada |
| 25 Dec | One spoken word does not change the language of the conversation | A lone "no" in Odia is heard as Bengali, and in Malayalam as English |
| 25 Dec | Photos are searched on the phone, with SigLIP inside the app. This replaces Gemma 4 on the server | People don't want their photos sent anywhere, even as small copies. It finds them about as well. The app grows from 16 MB to about 260 MB |
| 25 Dec | Both spellings of a name are searched before a contact is chosen | Speech to text writes a name in either script, so the choice must not depend on which one |

**Fallback:** if Android won't run on the test phone, or the WhatsApp task can't be made reliable, we switch
early to **Sunao**. That's a mobile web page where a learner recites a photographed study page and hears
what they got right and missed.

## Open questions

- What does **#rules** on the Sarvam Discord say? Nobody has read it yet.
- **Should we declare the app an accessibility tool?** It would let us press switches like Wi-Fi. But Google's rules allow that label only for apps made mainly for people with disabilities, and name voice assistants as an example that does not qualify. It stays off unless we both decide otherwise.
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
| Three Sarvam products in the code | 30 | Four in the code: Saaras, 105B, Prism and Bulbul |
| Commits on five days (25 to 29 Dec) | 15 | 3 of 5 |
| Two social posts, tagging @SarvamAI and @SarvamForDevs with #SarvamYearEndHackathon | 20 | 0 of 2 |
| Feedback form | 10 | Not started |

## Known limits

- Google Play doesn't allow the accessibility API to power autonomous agents, so users install the APK directly.
- Some bank and payment apps refuse to run while an accessibility service is on. KaryaAI switches its own off when a payment app it knows opens, but only the user can turn it on again. An app that objects to KaryaAI being installed at all would still refuse.
- Speech and screen text are processed on Sarvam's servers, not on the phone.
- iPhones aren't supported: apps there can't control other apps.

## Work log

### Precision checklist: in progress
- Screen capture compares successive accessibility snapshots, and Do mode rechecks the target just before acting. Off-screen nodes are filtered and the Do-mode screen payload uses an estimated character budget that prioritises controls.
- Added a richer phone/server screen payload, content/full signatures, a shared loop guard and step budget, English routing for simple commands, Saaras v4 app/settings keyterms, and rejection of previously doubted Do-mode steps. Wi-Fi and Bluetooth routes open settings for the user; they do not claim to toggle them.
- The requested work remains incomplete: the existing server sends screen labels to Sarvam, while the requirement says screen text stays on the local server. Remote LLM grounding requires that text. Do not assume the current implementation meets the privacy rule. Screen details still leave the local server on the existing path.
- Added structured recent-step history, local fuzzy recovery requiring confirmation, guarded gesture retry, timer routing, and local redacted JSONL task diagnostics with a non-replaying candidate-cache scaffold. The existing remote-model screen-text conflict remains unresolved.
- Android build and unit tests and server tests pass. Real-device settling, filtering, signatures, gesture dispatch and loop behaviour have not been measured. The loop guard can stop on legitimate repeated content; gesture retry requires fresh user approval and is excluded for confirmed or consequential actions, system apps and known system permission windows. The 220-element cap remains; the privacy requirement is not satisfied by the current remote screen-walking architecture.

### Mode and lesson improvements (branch work)
- Added explicit Do and Teach choices to the chat and floating panel. Safety decisions still take precedence, and a failed safety check falls back to teaching.
- During a lesson, questions can be typed or spoken from the floating panel. The guide pauses while it answers and then checks the screen again.
- Added warnings for recognisable installation, deletion and security steps, plus a stop for repeated scrolling. Warnings are label-based and do not scan files. Real-phone testing is still needed.

Newest first.

### 29 Dec
- Prepared the server for Render: `render.yaml`, a shorter package list, and `KEEP_LOGS`, which turns off task logs and keeps what users said out of the server's output. `server/qr.py` can show the code for any server address.
- Checked on a laptop with a clean install of only those packages: the server starts, uses about 57 MB, and refuses requests without the password. 386 server tests pass.
- It is live on Render. Checked over the internet from a laptop: a wrong password is refused, a typed alarm request took 0.6 s, a typed question in Hindi 2.5 s, and its speech 1.8 s more. Not tried from a phone yet.

### 27 Dec
- A task did its work, then went back and did it again the long way, and ended with a vague message. Found in the logs of a real session, fixed, and repeated on the OnePlus with typed requests:
  - Nothing asked "is it done?" after a step, only "what next?", so it always found something more to do. Now it checks first. Brightness is moved once instead of three times, and dark mode, screen timeout and the stopwatch end when they are done.
  - It no longer goes back by itself when it is unsure. If it is stuck it checks whether the task is done already, and otherwise says how far it got and what it could not find.
  - "USB debugging" was never found, because Android hides that switch from us and the page was read while it was still empty. It now waits for the page, and tells the user that only they can see and press it.
  - It does not call its own work "already so", and an ordinary setting that can be turned back needs no extra yes.
  - "Go back to KaryaAI" opens KaryaAI. "Which phone is this?" is looked up instead of asking whether to look.
  - The model is now told which app is open, and the phrase rules described in the next entry are gone. See the decisions.
  - On the real models: 76 of 80 screens (the four misses were right when repeated), 81 of 83 requests, 31 of 32 with an app open, 27 of 28 about looking after the user. The misses differ from run to run.
  - Not done yet: the same by voice on the phone. "Which app takes the most space?" was answered with the category "Apps"; that is fixed on the evals but not repeated on the phone.
- Tested tasks on a real OnePlus, and fixed what made them unclear. Each of these was repeated on the phone afterwards:
  - While a page opens, Android has nothing to read for a moment. That counted as "nothing changed", so steps that had worked were tried again or given up. The app now waits for the page, and looks again before it calls a step useless.
  - "Click on X" and "open X" press the thing with that name, also if it is written in another script or the name is a whole sentence, and the task ends when the page opens. No model is needed to pick it. Two that fit equally well are still asked about.
  - "Scroll down", "go back" and "home screen" are one step, and what scrolled off the top of a list is looked for there first.
  - Storage, battery, dark mode and about 20 more pages of the settings open directly through Android, because every maker arranges the menus differently. "How much storage is free" took 45 seconds and failed; now it takes about 4.
  - A new request while a task is waiting for an answer is now a new request, not the answer.
  - The phone sends the name of the open app with a request, so "shorts kholo" in YouTube or "calls kholo" in WhatsApp is about that app. The model that picks the tool is not told, because it then took everything to be about the open app.
  - A row in a list is called by its own name, not by the picture in it, and doubles are left out.
  - On the real models, 57 and 59 of 60 screens were right in two runs (58 before), and 80 of 83 requests. The misses differ from run to run.
- A man's voice can be chosen in Settings, in all 11 languages. All voices were checked by measuring their pitch and turning them back into text; nobody has compared them by ear yet.
- The main screen says when screen access is off, and what to do if the phone blocks the switch. On a OnePlus this had stopped KaryaAI from hearing the next step in other apps, without a word about it.
- KaryaAI stays after a task and hears the next step without a tap, and it listens while a task runs: "stop", "no, open the clock instead", or "and after that, open YouTube", which it does next. Tried on the emulator with spoken requests in the mic signal; a news reader and family talk were ignored both during and after a task.
- Asked for something a second time, it does it again instead of saying from memory that it is already done.
- Turning on screen access takes fewer steps, and it no longer goes off after every use. Tried on a Pixel emulator; the pages of OnePlus and Samsung have not been tried yet.
- KaryaAI now talks like a friend: new voices and everyday words instead of customer care language. In fraud and money matters it stays calm and plain, and says to call 1930 first if money was lost.
- A task can be interrupted by a tap on the character, by voice or by typing: stop, carry on, or something else instead. Tried on the emulator with the real models: a typed correction, and Carry on.
- The floating panel is smaller and is only open while the user talks, types, reads an answer or has to decide. After a task, the character goes to the edge of the screen.
- What was heard can be corrected with the pencil, and typing gets the same place as speaking.
- "Send my latest photo to myself" is understood, and goes to the user's own chat. If nobody was named, it asks who. Only tried with a stand-in for WhatsApp.
- Removed the lessons on the screen, with their code and checks.
- Fixed: while another app was slow, KaryaAI's own buttons did not react for up to 4 seconds, because the screen was read on the main thread. And a reply in English could change to Hindi halfway.
- Checks on the real models: requests 81 of 83, extras 31 of 31, care 24 of 24, screens 58 of 60, messages 42 of 42.
- No cable: `server/share.ps1` now does it all in one go, and **Settings > Connect without a cable** reads the code from a photo, on the phone. Tried on the emulator with a real tunnel and the real models, with the USB link removed. The laptop must stay on. For use without any laptop, the server needs a host.
- The release version crashed as soon as it read any picture, also under **Read a page**. The shrinker had removed parts of ML Kit. Fixed in `proguard-rules.pro`, and both were tried in the release version.
- New look: cards for the four tools, yellow for teaching and blue for doing, a soft glow around the pen mark, and small vibrations. Checked in light and dark mode; one icon was dark on dark, and is fixed. The longest Tamil word in a card still breaks over two lines.
- PIN, OTP, payment, send and delete words are now known in all 11 languages, and more bank and payment apps are never read. In Tamil and Malayalam, PIN has to be a whole word: it is spelled like "after", and a box for feedback made the whole page private. Native speakers should check these words.
- Fake addresses such as `sbikyc.in` are caught. `onlinesbi.com` and all `.sbi` addresses are the bank's own, and no longer called fake.
- Focus time does not keep the phone awake any more. With the phone in deep sleep, a session ended in the very second it should.
- Server: safe timing counters, a cap on saved steps, speech that takes too long gives a clear error, and one busy address no longer resets the limits of all.
- Merged `main` (Harshit's form filling) into `first-version`. Where both had built the same thing, one is left: "this screen" is the name for the page that is open ("current" means the same), and one way to say that a task is moving on. An app that is already open stays on its page.
- What KaryaAI typed is remembered by the name of the box, not its place on the screen, so filled boxes are still known after scrolling or when the keyboard opens.
- Tried on the emulator with a practice form laid out like a Google Form: one box was filled at the first try, and a whole form got its three required boxes. It was not submitted. Two gaps: it asked for a village it had been told, and after the last required box it scrolled around and asked what to do, instead of finishing. A form that keeps the required mark (*) apart from the question loses the box names.
- Checks after the merge: extras 31 of 31 with two new form requests, screens 59 of 60, requests 76, 77 and 79 of 81 in three runs. Just before the merge: 78 and 80. Close enough to be chance, but worth another look.
- KaryaAI has a face now, and looks after the user. Say "har ghante paani yaad dilana", "Instagram din me 30 minute", "25 minute padhai karni hai", "aaj kitna phone chalaya", or open **I look after you** from the home screen. Everything is off until turned on. Two new permissions are explained there: notifications, and Android's record of time in apps.
- It is better company: it tells a joke, a riddle or a story when asked. Before, it said that it could not tell jokes.
- Tried on the emulator with the real models, from typed text: opening YouTube during focus time brought the call back within a few seconds, and the reminders for an app's limit, rest and water came by themselves, within about 5 minutes. Bedtime has only been tested in code.
- Request checks with the four new tools: 24 of 24 for the new `care` set, 78 of 81 requests and 27 of 29 extras. The version before scored 78 and 28 in the same hour. Four touchy requests, six times each: 20 of 24 now, 22 of 24 before. Too close to tell apart, but worth watching when more tools are added.
- The nine translated languages have the new text too. One line was plainly wrong (Marathi said "eyeglasses" for glasses of water) and is fixed. The others still need native speakers.
- Most of the gaps and all the extras from our list are now in the app. Still open: teaching outside Settings, and checks by native speakers. New: reading and explaining a page, study questions, form filling, official websites, fact checks, long press, sideways swipe, drag, turning Bluetooth on and off, 11 screen languages, and a chat that is still there after a restart. What has been tried is in the to-do list. Nothing of this has been on a real phone yet.
- "Turn on Wi-Fi": Android 16 leaves that switch out of what we can read. KaryaAI now opens the full Wi-Fi page, where our panel does not cover the switch, and asks the user to tap it. It also used to show an older Settings page if one was still open.
- A photo could have gone to the wrong person when two contacts had exactly the same name: the first one was taken. Now nothing is sent, and the user chooses.
- KaryaAI sometimes said "I can't fill in forms" or "I can't delete alarms", although it can. Prism now notices, and the model must look at its tools again. The same safety checks follow, and PIN and payment requests were still refused each time (10 of 10).
- If it explains menus in words although it could show them, it now starts the lesson instead.
- Replies and questions in the wrong language, or in English letters, are translated before they are shown. Our own item numbers no longer appear in questions.
- Steps that are plain to see are taken without thinking first, about 1 second instead of 3.
- Screen checks: 58 and 57 of 59. Requests: 80 of 81. Extras: 29 of 29. Messages: 42 of 42. Lessons: 23 of 30 before the change above and 26 after it. The version of 25 Dec got 26 in the same hour, so the 28 we noted then was a good run.
- `server/share.ps1` opens a Cloudflare tunnel for people without a cable. Tested with a pretend tunnel only.

### 26 Dec
- Requests to delete, turn off or change something that is already there now reach the screen tool. Right after setting an alarm it used to say that it had no way to delete one: 26 of 48 such requests got through before, 44 of 48 with the first new wording. The final, simpler wording got 6 and then 7 of 7 in the new `after` set, and 81 and then 80 of 81 requests. The miss was "set an alarm" without a time, where it once made up a time instead of asking.
- Do mode in the Clock app, from a failed run: an open item ("Collapse 6:00 AM alarm") is marked as open, pressing something that is already selected is questioned once, and a tap that led nowhere is undone before the user is asked. Screen evals: 51 of 51 in one run and 49 in the next, since the model varies. Setting and then deleting an alarm in Hindi works from start to finish on the emulator.
- After a yes, the step now records what the user agreed to. Before, it deleted the alarm and then said that it might never have existed.
- A task that waits for screen access goes on once access works again. After an app update Android can bring the same service object back, and the task then waited for a new one until it timed out. That exact case has not come up again on the emulator since the fix.
- The second spelling of a contact's name no longer copies an example from the prompt (it gave "Ravi" for राहुल in about half the tries; the phone already refused such a spelling, so nobody wrong was picked).
- Thinking about a step is limited to 1000 tokens, and thoughts that were cut off are handed back for the decision. Slow steps went from about 5.8 to 3.5 seconds, with the same score on the evals.
- Steps on the panel and in the chat are shown in the app's language, and it says that it is waiting while screen access is off. Local logs are deleted after 3 days.
- Fixed what a session on the OnePlus showed. "Delete the 6 o'clock alarm" failed there because the phone has two clock apps: the alarm was in the OnePlus Clock, and the task opened Google's. "Clock" now opens the one that has the alarms.
- In tasks, the model again sees what was done so far in plain words, with the user's own answers. After the merge it got only codes and numbers, so an answer to "which one?" never reached it.
- Steps in tasks are faster. Class names and positions no longer go to the model, and it is no longer asked to repeat each step back. On six real screens from the phone the typical step went from 4.1 to 2.7 seconds. It can still think for 8 seconds or more on a hard screen. 47 of 48 test screens right (46 before).
- The spoken "did you say ...?" question before every task is gone. It added 2 to 6 seconds each time. The words are shown in the chat, and sending, calling or deleting still needs a Haan.
- KaryaAI decides between doing and teaching from what the user says, as planned. The two buttons are optional, and tapping a chosen one again turns it off. Before, "Do it for me" was always on, so "sikhao" did the task instead of teaching it.
- Simple English commands ("set a timer for 5 minutes") run at once, without a question. "Turn on dark mode" is no longer one of them: that only opened the settings page, while KaryaAI can do it itself.
- If Android has stopped our screen access although its switch still says "on", KaryaAI says so, opens the page, and goes on with the task once it works.
- The server no longer prints a logging error for every request, and tests no longer write among the logs of real tasks.
- KaryaAI now works only while it is being used (on by default, can be changed in Settings). Screen access goes off 2 minutes after the last use, or as soon as the phone locks. Photos are prepared only while KaryaAI is open, so the first preparation takes longer to finish. If a task needs screen access that KaryaAI gave up, it opens Android's page, waits up to 2 minutes, and goes on by itself. Tried on the emulator with the real models: "How much storage is free?" waited, then gave the right answer.
- A payment was blocked on a real phone, probably because KaryaAI had screen access. It now switches that access off completely when a payment app it knows opens. A notification and a line on the home screen lead back to Android's page to turn it on, or the user holds both volume keys once that shortcut is set up. Settings has a switch for this, and a button to switch access off by hand for apps we don't know. Tried on the emulator (Android 16) with a stand-in bank app: off within a second, and back on with the volume keys. Not yet tried with a real payment app.
- Merged `feature/clear-modes-and-teaching` into `first-version`. Conflicts were small and both sides were kept. Server tests (215) and Android unit tests (41) pass, and the app builds. The merged version has not been tried on a phone yet.

### 25 Dec
- Photo search for someone who has just installed the app: tried on the real phone with 4,654 pictures and nothing prepared. 25 seconds after opening the app, a search by date took 1.9 seconds and one by description 7.4 (before: about 20). The Photos permission shows how far the preparation is.
- First photo searches on the real phone, by voice. "The first photo I took the day before yesterday" failed there for four reasons, all fixed: "try again" went tapping through the Gallery app instead of searching again, it said that screen access was off when it was on, only the Camera folder was searched, and it could not start from the oldest photo.
- After a yes, the reason of an old failure was kept as if the user had said it, so the next try was refused. The day of one photo search was also kept for the next, unrelated one. Both fixed.
- Looking at photos is twice as fast, and is done ahead of time. Once that was finished on the phone (4,654 pictures), a search took 1.3 to 2 seconds up to the reply.
- For a WhatsApp photo to राहुल, the model sometimes gave "Ravi" as the second spelling, which could have led to the wrong person. The app now drops a second spelling that does not sound like the same name.
- Photo search now happens entirely on the phone. Before, small copies of the last 120 photos went to Sarvam to be described. The server can no longer receive photos at all. Tried on the emulator with 38 photos: temple, wedding, one day in December, and an elephant that is in none of them.
- "Kal", "last month" and weekdays are now real dates, so photos from one day are found without looking at the rest. A request to see a photo ("dikhao") is no longer taken for a request to be taught.
- Replies no longer start with the language and time, which would have been read aloud.
- First task in another app on the real phone: "phone mein kitni storage khali hai?" gave the right answer, 12 GB of 128. But it first scrolled up and down the page seven times, because the phone shows only used and total space, never "free". It is now told to subtract, and can't scroll in circles. The same question went from 37 seconds to 21.
- Checked speech in 11 languages on the real models: 44 requests and 55 spoken answers, clean and with noise. Requests: 44 of 44 clean, 43 of 44 with noise. Answers: 110 of 110. Fixed what it showed: payments were refused in different and sometimes misleading ways, an English request got a Hindi answer, a one-word answer switched the language, and errors were always told in Hindi.
- Checked photo search with 38 real photos: in the 17 searches that had a matching photo, the first result was right every time.
- Contacts saved in the other script are now found, in tasks and for WhatsApp photos. Tried on the emulator: "Sita ko SMS bhejo" found सीता, typed the message and asked before sending. Before this it searched for the same name again and again. The first step also got faster, from 12 seconds to 3, because the check no longer rejects searching for someone who is not in the list.
- "Mummy ko kal wali photo bhejo" often only showed the photo. It now asks to send it (16 of 16, before 6 of 16).
- When the volume is at zero, KaryaAI says so in the chat and shows the volume slider.
- The Yes and No buttons under a photo were hidden behind the text box once the photo had loaded. Fixed.
- Teach mode scrolls the page by itself instead of asking the user to swipe, and says nothing until it has found the next thing to tap. The swipe arrow and its phrases are gone. Tried on the emulator with the real models: it scrolled twice in Settings and marked the right row.
- On the real phone, the new screen timer lesson led to the right place but did not stop: after the time was tapped, it asked for the same tap again, then to scroll and go back. The OnePlus seems not to report which option is selected. The server now ends the lesson from what the user tapped, and never asks for the same tap twice.
- Teach mode gave wrong steps for "how do I turn off my screen timer" on the real phone. Rebuilt it: it works out what the user means, picks each step from the real screen, can send the user back, remembers where it has looked, and says when the phone does not offer something. Also fixed: a lesson could wait for ever on a page that cannot scroll, told the user to tap an option that was already chosen, and lost taps made while it was thinking. Someone who writes in English no longer gets Hindi replies after an action. Without screen access, the worded answer now names the right menu. Added 30 whole lessons to `server/evals/`. Tried the screen timer lesson on the emulator with the real models.
- New look, and chat as well as voice. The home screen is a conversation with a text box; examples are shown before the first message. Tasks show their steps, replies can be read aloud or copied, and a message that could not be sent can be tried again. The floating panel has a keyboard button, so requests and answers can be typed over other apps. The mic permission is now optional. Tried on the emulator with the pretend Sarvam: chat, a typed yes and no, a task with three questions, teach mode, dark mode, and the largest text size.
- KaryaAI can now do tasks inside other apps. It reads the whole screen, takes one step, looks at the result and carries on. It asks when there is a choice (two people called Rahul), when a step would send, call or delete, and it waits while the user answers a permission box. Tried on an emulator with the real models: dark mode, brightness, free storage, reading a contact's number, sending an SMS, starting a call and saying Nahi, the camera's permission boxes, and a YouTube search. PIN and payment requests are refused.
- Bugs found that way and fixed: it picked Rahul Sharma when asked for Rahul Verma, a page's own text could make it ask the user a dangerous question, message boxes in some apps were not read, and a "no" ended with a confusing reply.
- Messages are typed in the user's exact words. Before this, the whole instruction was once typed as the message, and "main station pahunch gaya" became "मुख्य स्टेशन".
- Fixed three weak spots the checks found: "how do I set an alarm" sometimes set one, a recharge was once taken for an ordinary task, and it asked needless questions such as "today or tomorrow?".
- The app now says plainly that all words on the screen are sent while it does a task.
- Ran six tasks on the phone from typed text with the real models: text size up and back, open YouTube, message check, UPI practice, and the ringtone lesson as far as the list of ringtones. All worked. When two items are both right, teach mode now names both instead of saying it is not sure.
- Added a check on the real models (`server/evals/`): 56 things people might say and 42 messages. It found that 1 in 5 requests got no answer, and that the agent once said "alarm set" in Bengali without setting it. Both fixed. The scam check no longer calls bank, OTP and delivery messages dangerous. The app now also listens after a question that has no question mark.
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
