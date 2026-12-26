"""Keep configured credentials out of application and server log records."""

from __future__ import annotations

import logging
import traceback


class RedactKey(logging.Filter):
    def __init__(self, secret: str):
        super().__init__()
        self.secret = secret

    def _clean(self, value: str) -> str:
        return value.replace(self.secret, "[redacted]") if self.secret else value

    def filter(self, record: logging.LogRecord) -> bool:
        if record.name == "uvicorn.access" and isinstance(record.args, tuple):
            # Its formatter needs the details one by one.
            record.args = tuple(self._clean(a) if isinstance(a, str) else a for a in record.args)
        else:
            record.msg = self._clean(record.getMessage())
            record.args = ()
        if record.exc_info:
            record.exc_text = self._clean("".join(traceback.format_exception(*record.exc_info)))
            record.exc_info = None
        elif record.exc_text:
            record.exc_text = self._clean(record.exc_text)
        if record.stack_info:
            record.stack_info = self._clean(record.stack_info)
        return True


def protect_handlers(secret: str) -> None:
    """Protect root and explicitly configured server handlers, including access logs."""
    handlers = list(logging.getLogger().handlers)
    for item in logging.Logger.manager.loggerDict.values():
        if isinstance(item, logging.Logger):
            handlers.extend(item.handlers)
    for handler in set(handlers):
        if not any(isinstance(f, RedactKey) and f.secret == secret for f in handler.filters):
            handler.addFilter(RedactKey(secret))
