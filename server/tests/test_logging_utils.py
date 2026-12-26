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


def test_the_access_log_keeps_its_details():
    from uvicorn.logging import AccessFormatter
    record = logging.LogRecord("uvicorn.access", logging.INFO, __file__, 1, '%s - "%s %s HTTP/%s" %d', ("127.0.0.1", "GET", "/x?k=private-key", "1.1", 200), None)
    assert RedactKey("private-key").filter(record)
    line = AccessFormatter("%(client_addr)s %(request_line)s %(status_code)s", use_colors=False).format(record)
    assert "/x?k=[redacted]" in line and "200" in line
