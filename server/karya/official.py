"""The official website for common government work.

The addresses are written here by hand. The model only picks a topic, so it can never send anyone to a made-up or
copied website.
"""

from __future__ import annotations

# topic: (address, name to show, what it is for, in words the model can match)
SITES: dict[str, tuple[str, str, str]] = {
    "aadhaar": ("https://myaadhaar.uidai.gov.in", "myAadhaar (UIDAI)", "download or update Aadhaar"),
    "pan_income_tax": ("https://www.incometax.gov.in/iec/foportal/", "Income Tax Department", "PAN, linking PAN with Aadhaar, income tax return"),
    "passport": ("https://www.passportindia.gov.in", "Passport Seva", "new or renewed passport"),
    "driving_vehicle": ("https://parivahan.gov.in", "Parivahan", "driving licence, vehicle registration, traffic fine"),
    "voter": ("https://voters.eci.gov.in", "Election Commission of India", "voter card, name in the voter list"),
    "digilocker": ("https://www.digilocker.gov.in", "DigiLocker", "keep and show documents on the phone"),
    "provident_fund": ("https://www.epfindia.gov.in", "EPFO", "PF balance, claim and passbook"),
    "pm_kisan": ("https://pmkisan.gov.in", "PM-KISAN", "farmers' instalment"),
    "ayushman": ("https://beneficiary.nha.gov.in", "Ayushman Bharat (NHA)", "Ayushman health card"),
    "scholarship": ("https://scholarships.gov.in", "National Scholarship Portal", "student scholarships"),
    "ration": ("https://nfsa.gov.in", "National Food Security Portal", "ration card"),
    "labour_card": ("https://eshram.gov.in", "e-Shram", "e-Shram card for workers"),
    "birth_death": ("https://dc.crsorgi.gov.in/crs/", "Civil Registration System", "birth or death certificate"),
    "pension_life_certificate": ("https://jeevanpramaan.gov.in", "Jeevan Pramaan", "life certificate for a pension"),
    "gst": ("https://www.gst.gov.in", "GST", "GST registration and returns"),
    "train": ("https://www.irctc.co.in", "IRCTC", "train tickets and PNR"),
    "cyber_crime": ("https://cybercrime.gov.in", "National Cyber Crime Reporting Portal", "report online fraud; the phone helpline is 1930"),
    "other_government": ("https://www.india.gov.in", "National Portal of India", "any other government service"),
}

TOPICS = "; ".join(f"{topic}: {about}" for topic, (_, _, about) in SITES.items())
