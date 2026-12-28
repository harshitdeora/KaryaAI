# KaryaAI

A voice and chat agent for Android phones, in Indian languages. Talk or type normally, and KaryaAI does
one of three things:

- **Does it** for you: "टेक्स्ट बड़ा करो", "डार्क मोड चालू करो"
- **Explains it** in a few words, if you ask how something is done, and offers to do it for you: "रिंगटोन कैसे बदलते हैं?"
- **Stops**, when something could cost you money or your private details

It is a small character with a face, and it also looks after you if you ask it to: water, rest from the screen, bedtime, a daily
time limit for an app, and focus time for study or work.

**[Use it on your phone, step by step](#use-it-on-your-phone)**

Built for the Sarvam Year-End Hackathon.

## Status

This is an early version. It now runs on a real phone (OnePlus, Android 16) with the real Sarvam models, but only two
things have been checked there from start to finish: **setting an alarm by voice**, and **finding out how much storage is
free**, from typed text. The rest was tested on an emulator: tasks in
other apps with the real models and typed text, and the other rows with a **pretend Sarvam** that returns fixed answers.
The real WhatsApp has not been tried. Understanding speech was checked on the real models in 11 languages, with made voices.

| Feature | On the emulator |
|---|---|
| Chat by typing, in the app or in the floating panel | Works, with the pretend Sarvam. Not yet tried on the real phone |
| Do a task in another app, step by step | Works for simple tasks: dark mode, brightness, an SMS, a call, free storage, a YouTube search. Each step takes a few seconds. You can interrupt it at any step, or add a next one, by voice too (voice tried on an emulator only). On the real phone only the free storage question has been tried, in Settings. Not yet tried by voice |
| Make text bigger or smaller | Works |
| Set an alarm | Works, and checks that Android has it. Also checked on the real phone |
| Explain how something is done | Says in words where it usually is, and offers to do it. Menu names differ between phones, so it can be a little off |
| Check a message for fraud | Works, by sharing or pasting the message |
| UPI practice with pretend money | Works |
| Find a photo by describing it or saying when it was taken | Works, on the phone itself: no photo is sent to a server. In a test with 38 photos, the first one shown was right in 31 of 33 searches, sometimes with a wrong one after it |
| Send a WhatsApp photo, after a yes | Works with a stand-in app, not tried with the real WhatsApp. If two contacts have the very same name, nothing is sent and you choose |
| Read out or explain a page: a photo, text you paste or share, or the screen that is open | Works. The words in a photo can have a wrong letter |
| Ask you questions about a page, to help you study | Works with typed answers: it says what was right and gives a score. Not tried with spoken answers. A page in English is asked about in the app's language |
| Fill in a form, one box at a time | On an open form, say “Fill this form” or tap **Fill form** in the floating keyboard. Answer each highlighted question or choose **Explain** or **Skip**. For one field, say “Write Bob in the Last name field.” Review the answers and submit it yourself. |
| Hold something down for its menu, swipe sideways, or drag an icon into a folder | Works on a test list and on the emulator's home screen. Deleting asks you first |
| Turn Bluetooth or Wi-Fi on or off | Bluetooth works. For Wi-Fi it opens the right page, and you tap the switch (see Limits) |
| Open the official website for a government service, with the steps | It opens only addresses from a fixed list. The websites themselves have not been tried from the app |
| Focus time: "25 minute padhai karni hai" | Works. If you open YouTube or another social, video or game app, it calls you back within a few seconds. Not yet tried on the real phone |
| Reminders for water, rest and bedtime, and a daily time limit for an app | Work for water, rest and app limits. Bedtime was only tested in code. Reminders only, no app is blocked. Not yet tried on the real phone |
| Tell you how long you used the phone today | Works, on the phone itself |
| Check a claim: "is it true that...?" | Off until you fill in `WIKIPEDIA_CONTACT` (see `.env.example`). Not tried with real searches yet |

## How it works

| Step | Sarvam product |
|---|---|
| Listen | Saaras v4 (speech to text) |
| Understand, and pick one tool from a fixed list | Sarvam 105B |
| Work out the next step of a task from what is on the screen | Sarvam 105B for general tasks. Guided forms use the visible field labels and the answers you give, with Prism checks. |
| Do, explain or stop; checking each step; what is only background talk; signs of fraud | Prism |
| Speak | Bulbul v4 Flash (v3 for Punjabi, Tamil, Odia and Malayalam) |

The phone talks only to our server, and the server talks to Sarvam. The Sarvam key is never in the app.

Photos are searched on the phone by a model inside the app, [SigLIP](https://huggingface.co/google/siglip-base-patch16-224)
by Google (Apache 2.0, [converted](https://huggingface.co/Xenova/siglip-base-patch16-224) by Xenova). Only your words go to
the server, to work out what to look for. A photo leaves the phone only if you say yes to sending it to someone.

Reminders, app limits and focus time use Android's own record of which app was open and for how long, which you turn on yourself. That
record is never sent to a server, and it works without screen access. KaryaAI only reminds you. It does not block apps.

Some rules are plain code, so they hold whatever a model says:

- Silence, noise or an unclear answer never counts as a yes.
- It never taps on Android's permission boxes. It waits for you to choose.
- Payment and bank apps, and screens with a PIN, OTP or password box, are not read.
- It never says that a link or message is safe. It says "ख़तरा है" or "कन्फ़र्म नहीं हुआ".
- If two contacts match a name, it stops instead of choosing one.

Before a step that sends, calls or deletes, it asks you first. A model decides which steps
those are, with extra checks in code, so watch the screen while it works. It stops at Pay and Buy buttons. You can stop
it at any time with the ✕ button.

## Use it on your phone

There is no app to download yet. You start the server on a Windows laptop, then install the app from the laptop with a
USB cable. The commands are for PowerShell.

### 1. Get these ready

- An Android phone (Android 8 or newer) and a USB cable that carries data
- [Python 3.13](https://www.python.org/downloads/)
- [Android Studio](https://developer.android.com/studio). Open it once and finish its setup
- This project: on GitHub, choose **Code > Download ZIP**, then extract it
- A Sarvam API key. Without one you can still try the app with fixed answers (see step 2)

### 2. Start the server

Open the project folder in File Explorer, type `powershell` in the address bar and press Enter. Run these once:

```powershell
python -m venv .venv
.venv\Scripts\python -m pip install -r server\requirements.txt
copy .env.example .env
notepad .env
```

In Notepad, put your key after `SARVAM_API_KEY=` and save. Then start the server, and **keep this window open**:

```powershell
.venv\Scripts\python -m uvicorn karya.api:app --app-dir server --port 8000
```

**No key?** Start this one instead. It can't hear speech, so type or tap the examples in the app rather than using the mic:

```powershell
.venv\Scripts\python server\tests\fake_server.py
```

### 3. Connect the phone

1. On the phone, open **Settings > About phone** and tap **Build number** 7 times. On some phones it is under
   **Software information**, or is called **OS version**.
2. Search Settings for **USB debugging** and turn it on.
3. Connect the phone to the laptop. When the phone asks "Allow USB debugging?", tap **Allow**.

### 4. Install the app

Open a **second** PowerShell window in the project folder, the same way:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:Path += ";$env:ANDROID_HOME\platform-tools"

adb devices
```

Your phone should be listed with the word `device` next to it. Then run:

```powershell
adb reverse tcp:8000 tcp:8000
cd android
.\gradlew installDebug
```

The first time takes several minutes, because it also downloads the model for photo search (205 MB). The app takes about
260 MB on the phone. When it says `BUILD SUCCESSFUL`, KaryaAI is on your phone.

### 5. Open KaryaAI for the first time

1. Choose your language, then tap **Next** (आगे).
2. Tap **Turn on** (चालू कीजिए) beside each permission you want. You can skip the mic and type instead.

   | Permission | What it is for |
   |---|---|
   | Mic (माइक) | Hearing you |
   | See the screen (स्क्रीन देखना) | Doing tasks in other apps, the floating character, and WhatsApp photos |
   | Notifications (नोटिफ़िकेशन) | A reminder to turn screen access on again after a payment |
   | Change text size (अक्षर बड़े करना) | Making text bigger or smaller |
   | Photos (फ़ोटो) | Finding or sending a photo |

3. For **See the screen**, Android opens the page where KaryaAI is listed. Tap **KaryaAI**, turn the switch on and tap **Allow**.
   On some phones you first tap **Downloaded apps** or **Installed apps**. You only do this once, and again after using a payment app.
4. Tap **Start** (शुरू कीजिए).

### 6. Talk or type

1. Tap the mic and speak normally. It stops listening when you pause, and answers aloud. Or type in the box and tap send:
   then it answers in text. Tap the speaker under a reply to hear it.
2. Try one of these:

   | Say | What happens |
   |---|---|
   | "टेक्स्ट बड़ा करो" or "Make the text bigger" | The text on your phone gets bigger |
   | "सुबह 6 बजे का अलार्म लगाओ" or "Set an alarm for 6 in the morning" | The alarm is set |
   | "रिंगटोन कैसे बदलते हैं?" or "How do I change the ringtone?" | It tells you where that is, and asks if it should do it for you |

3. Before sending anything, it asks you. Say, type or tap **Yes** (हाँ) or **No** (नहीं).
4. Did it hear you wrong? Tap the pencil beside what you said, correct it, and send it again.
5. Go on step by step. After a task the small character stays for 30 seconds with its mic on, so just say the next thing. Say "that's all" when you are finished.
6. It also listens while it works in another app. Say "stop", "no, open the clock instead", or "and after that, open YouTube". Noise and people talking to each other are ignored.
   Or tap the character: it waits, and you can say or type what you want, or tap **Stop** or **Carry on**.
   If you would rather not have the mic on by itself, turn off **Keep listening during and after a task** in Settings.

More to try:

- **In other apps:** with **See the screen** on, the small character rests half behind the edge of the screen. Tap it to talk or type. It gets out of the way as soon as you have said what you want, and goes back to the edge when you need nothing more. You can drag it to either side.
- **Tell it what to press:** "archive पर click करो", "calls kholo", "neeche scroll karo", "wapas jao". It presses what has that name on the screen in front of you, whichever script it is written in.
- **Ask about your phone:** "phone me kitni storage khali hai", "battery kitni bachi hai", "dark mode band karo".
- **A man's or a woman's voice:** choose it in Settings, under the language.
- **Start again:** the pencil at the top starts a new chat.
- **Got a strange message?** Select it, tap **Share**, and choose **KaryaAI**. Or tap **+** and paste it under **Check a message**
  (मैसेज जाँचिए).
- **New to UPI?** Tap **Practise UPI** (UPI सीखिए). The shop and the money are pretend.

### Next time

The app stays on your phone, so you only need to:

1. Start the server, with the same command as in step 2.
2. Connect the cable. In a second PowerShell window, run:

   ```powershell
   & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb" reverse tcp:8000 tcp:8000
   ```

Run that command again whenever you reconnect the cable. Or leave the cable out: see [below](#without-a-cable-or-for-someone-elses-phone).

### If something goes wrong

| Problem | What to do |
|---|---|
| "KaryaAI can't be reached" | Check that the server window is open, then run the command under **Next time** again |
| KaryaAI answers, but you hear nothing | Turn up the volume with the button on the side of the phone |
| "I didn't hear anything" every time | The server without a key can't hear speech. Type, or tap an example |
| The **See the screen** switch is grey | Tap it once anyway. Go back to KaryaAI, tap **Open app info**, then the three dots at the top, then **Allow restricted settings** |
| `adb devices` shows nothing | Try another cable or USB port, and check that USB debugging is on |
| `adb devices` says `unauthorized` | Unlock the phone and tap **Allow** |
| The install is blocked on a Xiaomi, Redmi or POCO phone | Also turn on **Install via USB** in Developer options |
| `JAVA_HOME is set to an invalid directory` | Set it to the folder of your own JDK, version 17 or newer |

### Without a cable, or for someone else's phone

The app has to be on the phone first (step 4, or the file described below). After that, no cable is needed. A free Cloudflare
tunnel gives the server on your laptop an address that the phone can reach from anywhere, on Wi-Fi or mobile data.

1. Install it once: `winget install Cloudflare.cloudflared`.
2. From the project folder, run `powershell -ExecutionPolicy Bypass -File server\share.ps1`. It starts the server too, if it is not
   running. The first time, it makes a password and saves it in `.env`. Then it shows a square code.
3. In the app, open **Settings > Connect without a cable** (at the bottom) and take a photo of the code. It says **Connected**.

Keep that window open and the laptop awake: the laptop is still the server. The address is new each time, so take a new photo
after you start it again. To go back to the cable, empty the **Server address** box.

Anyone who has the address and the password can use up your Sarvam credits, so show the code only to people you trust. To
change the password, empty `APP_TOKEN=` in `.env`, close the server, and run the command again.

To give the app to someone without a laptop, build it with `.\gradlew assembleRelease` and send them the file ending in
`arm64-v8a-release.apk` from `android\app\build\outputs\apk\release` (almost every phone since 2017 can use it). They open it on the phone
and allow the install when Android asks. Then they turn on **See the screen**; if that switch is grey, see the table above.

## Run the tests

From the project folder, with the first three lines of step 4 already run in the same window:

```powershell
.venv\Scripts\python -m pytest server\tests -q
cd android
.\gradlew testDebugUnitTest
```

## Limits

- Speech is processed on Sarvam's servers, not on the phone. When you speak, names of up to 41 launchable apps are also sent to Sarvam to help recognise them. The screen is also processed there: **all the words on the screen while it does a task**. Text already typed in boxes is left out,
  and numbers that look like card numbers or codes are hidden.
- Each photo has to be looked at once before it can be found, about 11 a second on our phone. KaryaAI starts on this by itself once
  Photos is allowed, for the newest 5,000, beginning with those from the camera. If you search before it is done, you get what it has seen so far, and more appears as it goes on.
- Do-mode diagnostic logs are stored locally in `server/logs/` and can contain screen text, messages and model responses. The folder is ignored by Git, and records older than 3 days are deleted when a new day's first task runs.
- Screen access stays on, so that you don't have to turn it on each time. KaryaAI reads the screen only while it does something you asked for. To have the access go off 2 minutes after
  you finish and when the phone locks, turn on **Only while I am using it** in Settings.
- Reminders come through Android's alarms. An app's time limit can be noticed up to about 5 minutes late, and a battery saver that stops apps in the background can stop the reminders until you open KaryaAI again.
- Payment apps can refuse to work while KaryaAI can see the screen, so it switches that access off when one it knows opens. Android lets only you
  turn it on again: tap the notification, or hold both volume keys if you set up that shortcut on KaryaAI's accessibility page. For other payment apps, use
  **Switch screen access off now** in Settings first. If the app still refuses, close it fully and open it again.
- It can't use things that are only a picture, such as most games.
- Words in a photo are read on the phone, by Google's ML Kit (which may send Google figures about its own use, but not the photo). The words then go to Sarvam to be explained or read aloud. The photo does not. It reads English and the Devanagari script (Hindi, Marathi), not other Indian scripts.
- If fact checks are turned on, the search words go from our server to Wikipedia, with the contact you filled in. Without a clear answer there, KaryaAI says that it could not check.
- The chat is kept on the phone until you start a new one.
- Google Play does not allow autonomous agents to use the accessibility API, so the app is installed directly.
- Android 14 and later can hide sensitive switches, such as Wi-Fi and Airplane mode, from apps like ours. KaryaAI
  opens the right page, and you tap the switch yourself.
- The app and its speech work in 11 languages: Hindi, English, Bengali, Gujarati, Kannada, Malayalam, Marathi, Odia,
  Punjabi, Tamil and Telugu. The app's text in the nine others was translated by a model and has not been checked by people who
  speak them. Speech was tested with made voices, not with people.

## Font

Anek Devanagari by Ek Type, under the [SIL Open Font License](android/licenses/AnekDevanagari-OFL.txt).
