"""Pure exact five-method JUnit parser; no device or dispatcher imports."""
CLASS = "smallthingz.ui.components.NativeButtonOutlineLayoutIntegrationTest"
METHODS = frozenset(['customButtonAndContentProvidersRemainIndependentAndReturnToOwnedRefreshes', 'failedReturnToOwnedProviderCannotReuseAPreviousLayoutKey', 'intermediateExternalOutlineRefreshCannotReuseAnOlderLayoutKey', 'ownedQueriesRepeatOnlyForChangedGeometryOrDensity', 'privateFontAndRtlContextsKeepLayoutClippingActionsAndRole'])

def validate_stdout(stream, exit_code):
    """Require five paired named successes, exact total, one OK5 and terminal -1."""
    block, active, completed, indices, terminal = {}, None, set(), set(), []
    ok_count = 0
    valid = True
    for raw in stream:
        line = raw.decode('utf-8', errors='replace').rstrip('\r\n')
        if terminal and line.strip():
            valid = False  # Terminal must follow all statuses and be the final nonempty line.
        if any(x in line for x in ('FAILURES!!!', 'INSTRUMENTATION_FAILED:',
                                   'INSTRUMENTATION_ABORTED:', 'Process crashed', 'shortMsg=')):
            valid = False
        if line == 'OK (5 tests)':
            ok_count += 1
        if line.startswith('INSTRUMENTATION_STATUS: '):
            key, sep, value = line[len('INSTRUMENTATION_STATUS: '):].partition('=')
            if sep and key in ('class', 'test', 'numtests', 'current'):
                if key in block:
                    valid = False
                block[key] = value
        elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
            code = line[len('INSTRUMENTATION_STATUS_CODE: '):]
            name = block.get('test')
            if name is not None:
                identity = (name, block.get('current'))
                valid &= (block.get('class') == CLASS and name in METHODS
                          and block.get('numtests') == '5' and identity[1] in ('1', '2', '3', '4', '5'))
                if code == '1':
                    valid &= active is None and name not in completed and identity[1] not in indices
                    active = identity
                elif code == '0':
                    valid &= active == identity and name not in completed
                    completed.add(name)
                    indices.add(identity[1])
                    active = None
                else:
                    valid = False  # Includes errors, ignored and assumption-skipped cases.
            elif code != '0':
                valid = False
            block = {}
        elif line.startswith('INSTRUMENTATION_CODE: '):
            valid &= (not block and active is None and completed == METHODS
                      and indices == {'1', '2', '3', '4', '5'} and ok_count == 1 and not terminal)
            terminal.append(line[len('INSTRUMENTATION_CODE: '):])
    passed = bool(valid and not block and active is None and completed == METHODS
                  and indices == {'1', '2', '3', '4', '5'} and terminal == ['-1'] and ok_count == 1 and exit_code == 0)
    return {'passed': passed, 'completed_methods': sorted(completed), 'expected_methods': sorted(METHODS),
            'ok_5_count': ok_count, 'terminal_codes': terminal, 'command_exit_code': exit_code,
            'scope': 'JUnit transcript only; floating-host, eight-fixture and cleanup acceptance are separate.'}
