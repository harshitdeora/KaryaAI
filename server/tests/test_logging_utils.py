import logging

from karya.logging_utils import RedactKey


def test_redacts_formatted_messages_and_exception_text():
    secret = "private-test-key"
    record = logging.LogRecord("karya", logging.ERROR, __file__, 1, "message %s", (secret,), None)
    try:
        raise ValueError(f"bad key {secret}")
    except ValueError:
        import sys
        record.exc_info = sys.exc_info()
    assert RedactKey(secret).filter(record)
    assert secret not in record.getMessage() and "[redacted]" in record.getMessage()
    assert secret not in record.exc_text and "[redacted]" in record.exc_text
