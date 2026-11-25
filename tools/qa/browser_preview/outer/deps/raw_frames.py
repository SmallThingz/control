"""Exact retained strict major-UI raw framing; no capture or hardware calls."""
import re

class Hold(ValueError):
    pass

def need(condition, reason):
    if not condition:
        raise Hold(reason)

def frames(raw):
    """Strict am text framing. Only stream fields may have continuation lines."""
    need(type(raw) is bytes and raw.endswith(b'\n'), 'partial_stdout')
    out, fields, kind, last = [], {}, None, None
    terminal = False
    for line in raw.decode('utf-8', 'strict').splitlines():
        need(not terminal or not line.strip(), 'data_after_terminal')
        prefix = next((p for p in ('INSTRUMENTATION_STATUS: ', 'INSTRUMENTATION_RESULT: ')
                       if line.startswith(p)), None)
        if prefix:
            new = 'status' if prefix == 'INSTRUMENTATION_STATUS: ' else 'result'
            need(kind in (None, new), 'mixed_bundle')
            kind = new
            key, sep, value = line[len(prefix):].partition('=')
            need(sep and re.fullmatch('[A-Za-z0-9_]+', key) and key not in fields, 'duplicate_or_bad_field')
            fields[key], last = value, key
        elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
            need(kind == 'status' and fields, 'status_without_bundle')
            code = line[len('INSTRUMENTATION_STATUS_CODE: '):]
            need(re.fullmatch('-?[0-9]+', code), 'status_code')
            out.append((kind, fields, code)); fields, kind, last = {}, None, None
        elif line.startswith('INSTRUMENTATION_CODE: '):
            need(kind == 'result' and fields, 'terminal_without_result')
            code = line[len('INSTRUMENTATION_CODE: '):]
            need(re.fullmatch('-?[0-9]+', code), 'result_code')
            out.append((kind, fields, code)); fields, kind, last = {}, None, None
            terminal = True
        elif kind and last == 'stream' and not line.startswith('INSTRUMENTATION_'):
            fields['stream'] += '\n' + line
        elif not line.strip() and kind is None:
            continue
        else:
            raise Hold('unframed_or_nonstream_continuation')
    need(terminal and kind is None, 'incomplete_stream')
    return out
