<div align="center">
  <img src="docs/karyaai.svg" width="80" height="80" alt="">
  <h1>KaryaAI</h1>
  <p><strong>Say what you need in your own language, and your phone gets it done.</strong></p>
  <p>Android 8+ · 11 languages · Kotlin and Python · Built on Sarvam AI</p>
</div>

People put off small phone tasks because the steps are hard to find, the words are in English, or they are afraid of pressing the wrong thing. KaryaAI is an assistant they can simply talk to, or type to. For every request it does one of three things:

| | What happens | For example |
| --- | --- | --- |
| **Does it** | Carries out the task on the phone, one checked step at a time | "डार्क मोड चालू करो" (turn on dark mode) |
| **Explains it** | Says in a few words how it is done, and offers to do it | "रिंगटोन कैसे बदलते हैं?" (how do I change the ringtone?) |
| **Stops** | Refuses when money or private details are at risk, and says why | "राहुल को ₹500 भेजो" (send ₹500 to Rahul) |

<table>
  <tr>
    <td width="25%"><img src="docs/screens/home.png" alt="Home screen in Hindi with a text box, a mic button and example requests"></td>
    <td width="25%"><img src="docs/screens/does.png" alt="KaryaAI has turned on dark mode in Android's settings and says so in Hindi"></td>
    <td width="25%"><img src="docs/screens/explains.png" alt="KaryaAI refuses to send money, then explains how to change the ringtone"></td>
    <td width="25%"><img src="docs/screens/picture.png" alt="KaryaAI explains a photo of an example electricity bill in simple Hindi"></td>
  </tr>
  <tr align="center">
    <td>Speak or type</td>
    <td>Does it</td>
    <td>Stops, and explains</td>
    <td>Explains a bill</td>
  </tr>
</table>

**[Watch the demo](https://youtu.be/UWEX58Cp1no)** (3 and a half minutes)

Built for the Sarvam Year-End Hackathon, in the Open Initiative track.

## Download the app

**[Download KaryaAI.apk](https://github.com/harshitdeora/KaryaAI/releases/latest/download/KaryaAI.apk)** (265 MB, Android 8 or newer, 64-bit ARM phones)

Open the file on the phone and allow installs from your browser if Android asks. Then choose a language and start talking. The first request can take about a minute while the free server wakes up.

## Things you can ask

| For | Say or type |
| --- | --- |
| **Alarms and timers** | "सुबह 6 बजे का अलार्म लगाओ" (set an alarm for 6 in the morning)<br>"10 मिनट का टाइमर लगाओ" (set a 10-minute timer) |
| **Phone settings** | "टेक्स्ट बड़ा करो" (make the text bigger)<br>"फ़ोन में कितनी जगह बची है?" (how much space is left on the phone?) |
| **Apps** | "यूट्यूब खोलो" (open YouTube) |
| **Photos** | "मंदिर वाली फ़ोटो ढूँढो" (find the temple photo)<br>"कल की फ़ोटो दिखाओ" (show yesterday's photos) |
| **Forms** | "यह फ़ॉर्म भरो" (fill this form). It asks for each answer and types it in. You check and submit. |
| **The screen or a page** | "इस स्क्रीन पर क्या लिखा है?" (what does this screen say?)<br>"ये पन्ना पढ़कर सुनाओ" (read this page aloud). It can also make a short quiz from the page. |
| **Pictures and files** | Add a photo, PDF, Word or text file with **+** and ask "आसान शब्दों में समझाइए" (explain it in simple words) |
| **Fraud** | "ये मैसेज असली है या नकली?" (is this message real or fake?). It warns about signs of fraud and never calls a link safe. |
| **Government services** | "आधार में पता कैसे बदलें?" (how do I change my address in Aadhaar?). It opens the official website. |
| **Focus and habits** | "25 मिनट पढ़ाई करनी है" (I want to study for 25 minutes)<br>"Instagram दिन में 30 मिनट" (Instagram, 30 minutes a day)<br>"हर घंटे पानी याद दिलाना" (remind me to drink water every hour)<br>"आज कितना फ़ोन चलाया?" (how much did I use my phone today?) |
| **How-to questions** | "How do I turn on dark mode?" |

It works in Bengali, English, Gujarati, Hindi, Kannada, Malayalam, Marathi, Odia, Punjabi, Tamil and Telugu, and understands mixed Hindi and English. "সকাল ৮টায় অ্যালার্ম দাও" and "அலாரம் காலை 7 மணிக்கு வை" set an alarm too.

## How it uses Sarvam

| Model | What it does here |
| --- | --- |
| **Saaras v4** | Turns speech into text. |
| **Sarvam 105B** | Picks the right tool, chooses each next step from the words on the screen, and writes the replies. |
| **Prism** | Decides between do, explain and stop, and checks if a step is risky, if it fits the request, if the task is finished, and if the user really said yes. |
| **Bulbul v4 Flash** | Speaks the replies, in a woman's or a man's voice. |

## How it works

```mermaid
flowchart TB
    accTitle: How KaryaAI handles a request
    accDescr: The phone app takes the request. On the server, Saaras writes down speech, Sarvam 105B plans and Prism decides. The phone acts, checks the result and asks for the next step. Bulbul speaks the reply.
    App["Phone: voice or text"] --> Hear["Saaras writes down speech"]
    Hear --> Think["Sarvam 105B plans one step"]
    Think --> Decide{"Prism decides"}
    Decide -->|"do"| Act["Phone: act and check"]
    Act -->|"next step"| Think
    Act -->|"finished"| Speak["Bulbul speaks the reply"]
    Decide -->|"explain or stop"| Speak
    classDef phone fill:#EEF1FF,stroke:#2336C9,color:#14183A
    classDef model fill:#FFF6D6,stroke:#BA8100,color:#453301
    class App,Act phone
    class Hear,Think,Decide,Speak model
```

1. The [server](server/karya/agent.py) turns a request into one of a fixed set of [tools](server/karya/tools.py). The app can do nothing outside these tools.
2. For a task in another app, the phone sends the words and buttons on the screen, and the server [proposes one step](server/karya/operate.py).
3. The phone [checks that the screen has not changed](android/app/src/main/java/app/karyaai/screen/Operator.kt), takes the step and looks at the result. This repeats until the task is done, for at most 30 steps.

Only the server holds the Sarvam API key. It is never in the app.

## Safety and privacy

- **No payments or secrets.** KaryaAI never makes a payment and never enters a PIN, password or OTP. It [blocks secret fields and the payment apps it knows](android/app/src/main/java/app/karyaai/screen/Guard.kt).
- **A clear yes first.** It asks before a step that it recognizes as sending, calling or deleting.
- **Permissions only when needed.** The first start asks for none. A task asks for the one it needs, then carries on.
- **On the phone:** chats, photo search, app usage, and reading the text in pictures and files.
- **Sent to our server and Sarvam:** voice recordings, requests, recent conversation, names of installed apps, form answers, and the words on the screen or in a file when a request needs them. Photos leave the phone only if the user shares one.

## Run it yourself

You need Git, Python 3.13 or 3.14, [Android Studio](https://developer.android.com/studio) with SDK Platform 37.2, a [Sarvam API key](https://dashboard.sarvam.ai/), and an Android phone with USB debugging or an emulator. The commands are for Windows PowerShell.

**1. Start the server**

```powershell
git clone https://github.com/harshitdeora/KaryaAI.git
Set-Location KaryaAI
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r server\requirements.txt
Copy-Item .env.example .env   # then set SARVAM_API_KEY in .env
.\.venv\Scripts\python.exe -m uvicorn karya.api:app --app-dir server --port 8000
```

**2. Install the app**, from a second terminal in the same folder

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
& "$env:ANDROID_HOME\platform-tools\adb.exe" reverse tcp:8000 tcp:8000
.\android\gradlew.bat -p android installDebug
```

The first build downloads about 205 MB for photo search. After reconnecting the cable, run the `adb` line again.

**3. Open KaryaAI**, choose a language and start.

If Android has greyed out the switch for screen access, open **App info**, tap the three dots and choose **Allow restricted settings**.

<details>
<summary><strong>Host the server, so that the app works without a cable</strong></summary>

1. On [Render](https://render.com/), create a Blueprint from this repository. [`render.yaml`](render.yaml) has the settings for the free plan.
2. Enter `SARVAM_API_KEY`, and an `APP_TOKEN` of at least 16 letters and numbers.
3. Add both lines to `android/local.properties`, which Git ignores, and build the app again:

```properties
karya.server=https\://your-service.onrender.com
karya.token=your-APP_TOKEN
```

People who install this app have nothing to set up. Someone who takes the app apart can find the `APP_TOKEN`, but not the Sarvam key, so `REQUESTS_PER_DAY` limits what the server can spend. The free server sleeps after 15 minutes without requests and then needs about a minute to wake.

</details>

<details>
<summary><strong>Tests and settings</strong></summary>

The automated tests need no Sarvam key:

```powershell
.\.venv\Scripts\python.exe -m pytest server\tests -q
.\android\gradlew.bat -p android testDebugUnitTest
```

[`.env.example`](.env.example) lists the server settings, including the models, the daily limit and `KEEP_LOGS`. With `KEEP_LOGS=yes`, the default on your own computer, task logs in `server/logs/` can include words from the screen. The settings for Render turn them off.

</details>

[PROJECT.md](PROJECT.md) has the design decisions and the work log.

## Credits

Speech, reasoning and decisions by [Sarvam AI](https://www.sarvam.ai/). On the phone, Google's [SigLIP](https://huggingface.co/google/siglip-base-patch16-224) ([ONNX version by Xenova](https://huggingface.co/Xenova/siglip-base-patch16-224)) searches photos and Google's ML Kit reads text. The font is [Anek Devanagari by Ek Type](android/licenses/README.md), under the [SIL Open Font License](android/licenses/AnekDevanagari-OFL.txt).
