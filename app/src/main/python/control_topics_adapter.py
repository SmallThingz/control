"""Call the original topics engine from the app without CLI stdio or defaults."""
import contextlib
import json
import sqlite3

from topics import Topics


class AppTopics(Topics):
    def __init__(self, database):
        try:
            super().__init__(database)
        except BaseException:
            # Opening SQLite can succeed before upstream setup encounters an error.
            if hasattr(self, "db"):
                self.close()
            raise


def dispatch(database, actor, arguments):
    try:
        if len(arguments.encode("utf-8")) > 32768:
            raise ValueError("Request exceeds 32 KiB")
        with contextlib.closing(AppTopics(database)) as bus:
            result = bus.dispatch(actor, json.loads(arguments))
        return json.dumps(result, ensure_ascii=False)
    except (ValueError, OSError, sqlite3.Error) as error:
        return json.dumps({"error": str(error)}, ensure_ascii=False)
