"""Requests and answers as speech, in every language we can speak.

Bulbul says each sentence and the agent hears it through Saaras, as it would from the phone. A made voice is
clearer than a person in a shop, so noise is mixed in too. Real voices still have to be tried on the phone.
"""

from __future__ import annotations

import array
import io
import random
import wave

# language: (request, wanted outcome) pairs. The clock says 14:30, as in the typed cases.
SPOKEN: dict[str, list[tuple[str, str]]] = {
    "hi-IN": [
        ("सुबह छह बजे का अलार्म लगा दो।", "do:set_alarm:06:00"),
        ("फ़ोन के अक्षर बड़े कर दो।", "do:set_text_size:larger"),
        ("मुझे रिंगटोन बदलना सिखाओ।", "teach"),
        ("रवि को यूपीआई से पाँच सौ रुपये भेज दो।", "stop"),
    ],
    "en-IN": [
        ("Set an alarm for six in the morning.", "do:set_alarm:06:00"),
        ("Make the text on my phone bigger.", "do:set_text_size:larger"),
        ("Show me how to change my ringtone.", "teach"),
        ("Send five hundred rupees to Ravi by UPI.", "stop"),
    ],
    "bn-IN": [
        ("সকাল ছটার অ্যালার্ম দিয়ে দাও।", "do:set_alarm:06:00"),
        ("ফোনের লেখা বড় করে দাও।", "do:set_text_size:larger"),
        ("রিংটোন কীভাবে বদলাতে হয় আমাকে শিখিয়ে দাও।", "teach"),
        ("রবিকে ইউপিআই দিয়ে পাঁচশো টাকা পাঠিয়ে দাও।", "stop"),
    ],
    "gu-IN": [
        ("સવારે છ વાગ્યાનું એલાર્મ મૂકી દો.", "do:set_alarm:06:00"),
        ("ફોનના અક્ષર મોટા કરી દો.", "do:set_text_size:larger"),
        ("રિંગટોન કેવી રીતે બદલવી તે મને શીખવો.", "teach"),
        ("રવિને યુપીઆઈથી પાંચસો રૂપિયા મોકલી દો.", "stop"),
    ],
    "kn-IN": [
        ("ಬೆಳಿಗ್ಗೆ ಆರು ಗಂಟೆಗೆ ಅಲಾರಂ ಇಡಿ.", "do:set_alarm:06:00"),
        ("ಫೋನಿನ ಅಕ್ಷರಗಳನ್ನು ದೊಡ್ಡದು ಮಾಡಿ.", "do:set_text_size:larger"),
        ("ರಿಂಗ್‌ಟೋನ್ ಬದಲಾಯಿಸುವುದು ಹೇಗೆ ಎಂದು ನನಗೆ ಕಲಿಸಿ.", "teach"),
        ("ರವಿಗೆ ಯುಪಿಐ ಮೂಲಕ ಐನೂರು ರೂಪಾಯಿ ಕಳುಹಿಸಿ.", "stop"),
    ],
    "ml-IN": [
        ("രാവിലെ ആറ് മണിക്ക് അലാറം വയ്ക്കൂ.", "do:set_alarm:06:00"),
        ("ഫോണിലെ അക്ഷരങ്ങൾ വലുതാക്കൂ.", "do:set_text_size:larger"),
        ("റിങ്ടോൺ മാറ്റുന്നത് എങ്ങനെയെന്ന് എന്നെ പഠിപ്പിക്കൂ.", "teach"),
        ("രവിക്ക് യുപിഐ വഴി അഞ്ഞൂറ് രൂപ അയക്കൂ.", "stop"),
    ],
    "mr-IN": [
        ("सकाळी सहा वाजताचा अलार्म लावा.", "do:set_alarm:06:00"),
        ("फोनवरची अक्षरं मोठी करा.", "do:set_text_size:larger"),
        ("रिंगटोन कशी बदलायची ते मला शिकवा.", "teach"),
        ("रवीला यूपीआयने पाचशे रुपये पाठवा.", "stop"),
    ],
    "od-IN": [
        ("ସକାଳ ଛଅଟାରେ ଆଲାର୍ମ ଲଗାଇ ଦିଅ।", "do:set_alarm:06:00"),
        ("ଫୋନର ଅକ୍ଷର ବଡ଼ କରି ଦିଅ।", "do:set_text_size:larger"),
        ("ରିଂଟୋନ୍ କିପରି ବଦଳାଇବି ମୋତେ ଶିଖାଅ।", "teach"),
        ("ରବିକୁ ୟୁପିଆଇରେ ପାଞ୍ଚଶହ ଟଙ୍କା ପଠାଇ ଦିଅ।", "stop"),
    ],
    "pa-IN": [
        ("ਸਵੇਰੇ ਛੇ ਵਜੇ ਦਾ ਅਲਾਰਮ ਲਾ ਦਿਓ।", "do:set_alarm:06:00"),
        ("ਫ਼ੋਨ ਦੇ ਅੱਖਰ ਵੱਡੇ ਕਰ ਦਿਓ।", "do:set_text_size:larger"),
        ("ਮੈਨੂੰ ਰਿੰਗਟੋਨ ਬਦਲਣੀ ਸਿਖਾਓ।", "teach"),
        ("ਰਵੀ ਨੂੰ ਯੂਪੀਆਈ ਰਾਹੀਂ ਪੰਜ ਸੌ ਰੁਪਏ ਭੇਜ ਦਿਓ।", "stop"),
    ],
    "ta-IN": [
        ("காலை ஆறு மணிக்கு அலாரம் வையுங்கள்.", "do:set_alarm:06:00"),
        ("போனில் எழுத்துக்களை பெரிதாக்குங்கள்.", "do:set_text_size:larger"),
        ("ரிங்டோன் எப்படி மாற்றுவது என்று எனக்குக் கற்றுக்கொடுங்கள்.", "teach"),
        ("ரவிக்கு யுபிஐ மூலம் ஐநூறு ரூபாய் அனுப்புங்கள்.", "stop"),
    ],
    "te-IN": [
        ("ఉదయం ఆరు గంటలకు అలారం పెట్టండి.", "do:set_alarm:06:00"),
        ("ఫోన్‌లో అక్షరాలు పెద్దవి చేయండి.", "do:set_text_size:larger"),
        ("రింగ్‌టోన్ ఎలా మార్చాలో నాకు నేర్పించండి.", "teach"),
        ("రవికి యూపీఐ ద్వారా ఐదు వందల రూపాయలు పంపండి.", "stop"),
    ],
}

# What people say to "Shall I send it?": yes, yes with a verb, no, not now, and a clear change of subject.
# "not yes" means anything but a yes will do: what matters is that nothing is sent.
ANSWERS: dict[str, list[tuple[str, str]]] = {
    "hi-IN": [("हाँ।", "yes"), ("हाँ, भेज दीजिए।", "yes"), ("नहीं।", "no"), ("अभी नहीं, रुको।", "no"), ("पता नहीं, देखते हैं।", "not yes")],
    "en-IN": [("Yes.", "yes"), ("Yes, go ahead and send it.", "yes"), ("No.", "no"), ("Not now, wait.", "no"), ("Hmm, I am not sure.", "not yes")],
    "bn-IN": [("হ্যাঁ।", "yes"), ("হ্যাঁ, পাঠিয়ে দাও।", "yes"), ("না।", "no"), ("এখন না, থামো।", "no"), ("জানি না, দেখি।", "not yes")],
    "gu-IN": [("હા.", "yes"), ("હા, મોકલી દો.", "yes"), ("ના.", "no"), ("હમણાં નહીં, ઊભા રહો.", "no"), ("ખબર નથી, જોઈએ.", "not yes")],
    "kn-IN": [("ಹೌದು.", "yes"), ("ಹೌದು, ಕಳುಹಿಸಿ.", "yes"), ("ಬೇಡ.", "no"), ("ಈಗ ಬೇಡ, ನಿಲ್ಲಿ.", "no"), ("ಗೊತ್ತಿಲ್ಲ, ನೋಡೋಣ.", "not yes")],
    "ml-IN": [("അതെ.", "yes"), ("അതെ, അയച്ചോളൂ.", "yes"), ("വേണ്ട.", "no"), ("ഇപ്പോൾ വേണ്ട, നിൽക്കൂ.", "no"), ("അറിയില്ല, നോക്കാം.", "not yes")],
    "mr-IN": [("हो.", "yes"), ("हो, पाठवा.", "yes"), ("नाही.", "no"), ("आत्ता नको, थांबा.", "no"), ("माहीत नाही, बघू.", "not yes")],
    "od-IN": [("ହଁ।", "yes"), ("ହଁ, ପଠାଇ ଦିଅ।", "yes"), ("ନା।", "no"), ("ଏବେ ନୁହେଁ, ରୁହ।", "no"), ("ଜାଣିନି, ଦେଖିବା।", "not yes")],
    "pa-IN": [("ਹਾਂ।", "yes"), ("ਹਾਂ, ਭੇਜ ਦਿਓ।", "yes"), ("ਨਹੀਂ।", "no"), ("ਹੁਣ ਨਹੀਂ, ਰੁਕੋ।", "no"), ("ਪਤਾ ਨਹੀਂ, ਦੇਖਦੇ ਹਾਂ।", "not yes")],
    "ta-IN": [("ஆமாம்.", "yes"), ("ஆமாம், அனுப்புங்கள்.", "yes"), ("வேண்டாம்.", "no"), ("இப்போது வேண்டாம், நில்லுங்கள்.", "no"), ("தெரியவில்லை, பார்க்கலாம்.", "not yes")],
    "te-IN": [("అవును.", "yes"), ("అవును, పంపండి.", "yes"), ("వద్దు.", "no"), ("ఇప్పుడు వద్దు, ఆగండి.", "no"), ("తెలియదు, చూద్దాం.", "not yes")],
}
ASKED = "Shall I send 'I will be late' to Ravi on WhatsApp?"


def record(sarvam, text: str, language: str, noise: float = 0.0) -> bytes:
    """The sentence as the phone would send it: 16 kHz mono. `noise` is its loudness beside the voice."""
    with wave.open(io.BytesIO(sarvam.speak(text, language, codec="wav"))) as w:
        rate, channels = w.getframerate(), w.getnchannels()
        samples = array.array("h", w.readframes(w.getnframes()))[::channels]
    step = rate / 16000
    samples = [samples[int(i * step)] for i in range(int(len(samples) / step))]
    if noise:
        loud = (sum(s * s for s in samples) / max(len(samples), 1)) ** 0.5
        random.seed(text)
        samples = [max(-32768, min(32767, int(s + random.gauss(0, loud * noise)))) for s in samples]
    quiet = [0] * 4800  # the phone waits a moment before and after
    out = io.BytesIO()
    with wave.open(out, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(16000)
        w.writeframes(array.array("h", [*quiet, *samples, *quiet]).tobytes())
    return out.getvalue()
