# KaryaAI

A voice agent for Android phones, in Indian languages. There is one mic button. You talk normally, and KaryaAI does
one of three things:

- **Does it** for you: "टेक्स्ट बड़ा करो"
- **Teaches you**, by drawing a pen mark around the next thing to tap on your own screen: "रिंगटोन बदलना सिखाओ"
- **Stops**, when something could cost you money or your private details

Built for the Sarvam Year-End Hackathon.

## Status

This is an early version. The Android app and the server run together on an Android 16 emulator, using a **pretend
Sarvam** that returns fixed answers. It has **not yet been run with the real Sarvam models, on a real phone, or with
the real WhatsApp**.

| Feature | On the emulator, with the pretend Sarvam |
|---|---|
| Make text bigger or smaller | Works |
| Set an alarm | Works, and checks that Android has it |
| Teach a task step by step on screen | Works in Settings. Android hides some switches from us (see Limits) |
| Check a message for fraud | Works, by sharing or pasting the message |
| UPI practice with pretend money | Works |
| Find a camera photo by describing it | Works |
| Send a WhatsApp photo, after a yes | Works with a stand-in app, not tried with the real WhatsApp |

## How it works

| Step | Sarvam product |
|---|---|
| Listen | Saaras v4 (speech to text) |
| Understand, and pick one tool from a fixed list | Sarvam 105B |
| Do, teach or stop; the next thing to tap; signs of fraud; matching photos | Prism |
| Describe photos | Gemma 4 on Token Factory |
| Speak | Bulbul v4 Flash |

The phone talks only to our server, and the server talks to Sarvam. The Sarvam key is never in the app.

Some rules are plain code, so they hold whatever a model says:

- Nothing is sent without a clear yes. Silence, noise or an unclear answer never counts as one.
- Payment and bank apps, and screens with a PIN, OTP or password box, are not read.
- In teach mode it only marks things that are really on the screen. If it isn't sure, it says so.
- It never says that a link or message is safe. It says "ख़तरा है" or "कन्फ़र्म नहीं हुआ".
- If two contacts match a name, it stops instead of choosing one.

## Run it

You need Python 3.13, a Sarvam API key, JDK 17 or newer, and the Android SDK. Commands are for Windows PowerShell.

**Server**

```powershell
python -m venv .venv
.venv\Scripts\python -m pip install -r server\requirements.txt
copy .env.example .env      # then put your Sarvam key in .env
.venv\Scripts\python -m uvicorn karya.api:app --app-dir server --port 8000
```

To try the app without a key or credits, run `.venv\Scripts\python server\tests\fake_server.py` instead.

**App**, with the phone connected by USB and USB debugging on

```powershell
adb reverse tcp:8000 tcp:8000
cd android
.\gradlew installDebug
```

Open the app, choose a language and turn on the permissions. If Android greys out the screen access switch, open the
app's info page, tap the three dots, and choose "Allow restricted settings".

To reach the server from anywhere else, set a long random `APP_TOKEN` in `.env`, and enter the HTTPS address and that
token in the app's settings. Without a token, the server refuses requests from outside your computer.

**Tests**

```powershell
.venv\Scripts\python -m pytest server\tests -q
cd android; .\gradlew testDebugUnitTest
```

## Limits

- Speech, and the names of buttons on screen while teaching, are processed on Sarvam's servers, not on the phone.
- Google Play does not allow autonomous agents to use the accessibility API, so the app is installed directly.
- Android 14 and later can hide sensitive switches, such as Wi-Fi and Airplane mode, from apps like ours. KaryaAI can
  lead you to that screen, but cannot mark the switch.
- The app's own text is in Hindi and English. Speech is set up for 11 languages, still to be tested.

## Font

Anek Devanagari by Ek Type, under the [SIL Open Font License](android/licenses/AnekDevanagari-OFL.txt).
