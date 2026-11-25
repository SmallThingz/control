"""Offline leaf gate for this exact future case. No capture, dispatch, permissive parser, or defaults.

Caller must supply ALL typed status rows, the actual terminal Bundle, and terminal/EOF facts
from its retained raw transport. This is not an adapter for any current major/perf operator.
"""
import base64
import hashlib
import json
import re

SELECTION = 'dev.aicore.app.phone.qa.ControlPhysicalBrowserPreviewTest#publicExamplePageProducesVisibleTabBitmap'
MODE = 'browser-public-preview'
CONTRACT = 'control-browser-public-preview-v1'
FILES = {'page.png', 'preview.png', 'overview.png'}
BASE_PREFIX = (('physical_artifacts_verified', None), ('physical_float_launch_armed', None),
               ('physical_float_window_observed', 'pre_create'),
               ('physical_float_window_observed', 'post_create'), ('physical_float_before_visible', None))
CAPTURE_ORDER = ('browser_preview_copy_requested', 'browser_preview_page_ready',
                 'browser_preview_bitmap_observed', 'browser_preview_copy_requested')
EXPORT_ORDER = ('page.png', 'preview.png', 'overview.png')


def verify(rows, final, expected_identity, *, terminal_success, stdout_eof, stderr_eof, junit_one_pass):
    def need(ok, why):
        if not ok:
            raise ValueError(why)
    need(terminal_success is True and stdout_eof is True and stderr_eof is True and junit_one_pass is True,
         'actual_terminal_both_eof_and_exact_junit_required')
    need(expected_identity.get('qa_selection') == SELECTION and expected_identity.get('qa_mode') == MODE
         and expected_identity.get('qa_contract') == CONTRACT, 'exact_case')
    need(all(k in expected_identity for k in ('verified_app_sha256', 'verified_test_sha256',
         'operator_source_revision', 'operator_library_revision', 'physical_floating_reference')), 'full_identity')
    # Scan every row first: negatives must reject even when sequence/identity are absent/malformed or late.
    for row in [*rows, final]:
        phase = row.get('qa_phase', '')
        need(isinstance(phase, str), 'phase_type')
        need(not any(word in phase.lower() for word in ('fail', 'reject', 'debt', 'unknown', 'required')), 'negative_phase')
        need(not row.get('browser_poisoned', False) and not row.get('browser_unowned_debt', 0)
             and not row.get('browser_rejected', 0), 'negative_owner')
    need(all(final.get(k) == v for k, v in expected_identity.items()), 'final_identity')
    for k in ('physical_cleanup_complete', 'physical_launch_contract_complete', 'physical_ime_selection_unchanged',
              'browser_owner_complete', 'browser_ready_seen', 'browser_cleanup_started', 'browser_close_returned',
              'browser_preview_steps_complete'):
        need(final.get(k) is True, 'positive_final_' + k)
    for k in ('browser_owned', 'browser_created', 'browser_destroyed', 'browser_close_requests'):
        need(type(final.get(k)) is int and final[k] == 1, 'exact_final_' + k)
    need(final.get('browser_poisoned') is False and all(type(final.get(k)) is int and final[k] == 0
         for k in ('browser_rejected', 'browser_unowned_debt')), 'explicit_zero_debt')
    need(final.get('browser_preview_visual_qualification') is False
         and final.get('browser_preview_keyboard_delivery') is False, 'no_visual_keyboard_claim')
    need(type(final.get('browser_preview_image_count')) is int and final['browser_preview_image_count'] == 3, 'image_count')
    need(final.get('browser_preview_url') == 'https://example.com/', 'fixed_url')
    for key, length in (('verified_app_sha256',64), ('verified_test_sha256',64),
                        ('operator_source_revision',40), ('operator_library_revision',40)):
        need(isinstance(expected_identity[key],str) and re.fullmatch('[0-9a-f]{'+str(length)+'}',expected_identity[key]) is not None, 'identity_syntax')
    def unique_pairs(pairs):
        obj = {}
        for key, value in pairs:
            need(key not in obj, 'floating_duplicate'); obj[key] = value
        return obj
    floating = json.loads(expected_identity['physical_floating_reference'], object_pairs_hook=unique_pairs)
    need(set(floating) == {'version','nonce','reference_sha256','content_width_px','content_height_px','density_dpi','rotation','display_id'}
         and floating['version'] == 'external-floating-fresh-v3', 'floating_fields')
    for key in ('content_width_px','content_height_px','density_dpi','rotation','display_id'):
        need(type(floating[key]) is int, 'floating_integer')
    w,h,d,r = (floating[k] for k in ('content_width_px','content_height_px','density_dpi','rotation'))
    need(floating['display_id'] == 0 and ((w,h,d,r) == (1000,782,421,0)
         or ((w,h,d) == (1560,1220,464) and r in (0,1,3))), 'floating_tuple')
    need(isinstance(floating['reference_sha256'],str) and re.fullmatch('[0-9a-f]{64}',floating['reference_sha256']) is not None, 'floating_reference')
    nonce = final.get('browser_preview_nonce')
    need(nonce == floating['nonce'], 'final_nonce_reference')
    need(isinstance(nonce, str) and len(nonce) == 32 and all(c in '0123456789abcdef' for c in nonce), 'nonce')
    task = final.get('browser_task_id')
    need(type(task) is int and task >= 0, 'concrete_task')
    def rect(value):
        need(isinstance(value, str) and re.fullmatch(r'-?(?:0|[1-9][0-9]*) -?(?:0|[1-9][0-9]*) -?(?:0|[1-9][0-9]*) -?(?:0|[1-9][0-9]*)', value) is not None, 'rect_syntax')
        v = tuple(map(int, value.split(' ')))
        need(all(-2147483648 <= x <= 2147483647 for x in v) and v[0] < v[2] and v[1] < v[3], 'rect_positive_int32')
        return v
    def window(row, stage):
        for k, expected in (('physical_owned_task_id', task), ('physical_observed_task_id', task),
                ('physical_observed_width_px', w), ('physical_observed_height_px', h),
                ('physical_observed_density_dpi', d), ('physical_observed_rotation', r), ('physical_observed_display_id', 0)):
            need(type(row.get(k)) is int and row[k] == expected, 'window_' + k)
        bounds = rect(row.get('physical_observed_logical_bounds'))
        need((bounds[2]-bounds[0], bounds[3]-bounds[1]) == (w,h), 'window_bounds')
        need(row.get('physical_observed_display_valid') is True and row.get('physical_observed_poisoned') is False, 'window_eligible')
        flags = row.get('physical_observed_window_flags')
        need(type(flags) is int and flags & (0x8 | 0x20000) == 0, 'window_focus_flags')
        if stage is not None:
            need(row.get('physical_observed_modes_initialized') is (stage == 'post_create'), 'window_modes_stage')
        if stage != 'pre_create':
            need(row.get('physical_observed_multi_window') is True and row.get('physical_observed_pip') is False, 'window_modes')
    streams = {}; ended = {}; sequence = -1; ready = bitmap = case = 0; copy_requests = set()
    prefix = capture = 0; rectangles = {}
    for row in rows:
        need(all(row.get(k) == v for k, v in expected_identity.items()), 'row_identity')
        seq = row.get('qa_sequence'); need(type(seq) is int and seq > sequence, 'sequence_missing_duplicate_regression'); sequence = seq
        phase = row.get('qa_phase')
        need(case == 0, 'positive_after_case_result')
        if prefix < len(BASE_PREFIX):
            expected_phase, stage = BASE_PREFIX[prefix]
            need(phase == expected_phase and (stage is None or row.get('physical_validation_stage') == stage), 'creation_progression')
            if phase in ('physical_float_window_observed', 'physical_float_before_visible'):
                window(row, stage)
            prefix += 1
            continue
        need(row.get('browser_preview_nonce') == nonce, 'row_nonce')
        if capture < len(CAPTURE_ORDER):
            need(phase == CAPTURE_ORDER[capture], 'capture_progression')
            capture += 1
        else:
            need(phase.startswith('browser_image_') or phase == 'browser_preview_case_result', 'positive_capture_repeat')
        if phase == 'browser_preview_copy_requested':
            name = row.get('browser_preview_image'); need(name == ('page.png' if capture == 1 else 'overview.png') and name not in copy_requests, 'copy_scope_once')
            need(type(row.get('browser_preview_task')) is int and row['browser_preview_task'] == final.get('browser_task_id'), 'copy_task')
            region = rect(row.get('browser_preview_window_rect'))
            # Source uses getLocationInWindow: this is Window-local, not screen coordinates.
            need(0 <= region[0] < region[2] <= w and 0 <= region[1] < region[3] <= h, 'copy_within_bound_window')
            rectangles[name] = region; copy_requests.add(name)
        elif phase == 'browser_preview_page_ready':
            ready += 1; need(ready == 1 and row.get('browser_preview_url') == 'https://example.com/'
                and row.get('browser_preview_secure_public_state') is True and row.get('browser_preview_visual_callback') is True and all(type(row.get(k)) is int and row[k] > 0
                for k in ('browser_preview_renderer_width', 'browser_preview_renderer_height')), 'page_evidence')
            region = rectangles['page.png']
            need((region[2]-region[0], region[3]-region[1]) == (row['browser_preview_renderer_width'], row['browser_preview_renderer_height']), 'page_rect_renderer_join')
        elif phase == 'browser_preview_bitmap_observed':
            bitmap += 1; need(bitmap == 1 and ready == 1 and row.get('browser_preview_bitmap_branch') is True
                and row.get('browser_preview_fallback') is False and type(row.get('browser_preview_bitmap_width')) is int and row['browser_preview_bitmap_width'] == 256
                and type(row.get('browser_preview_bitmap_height')) is int and 0 < row['browser_preview_bitmap_height'] <= 256, 'bitmap_evidence')
        elif phase.startswith('browser_image_'):
            need(capture == len(CAPTURE_ORDER) and ready == bitmap == 1 and len(copy_requests) == 2, 'export_after_capture')
            name = row.get('browser_preview_image'); need(name in FILES, 'fixed_image_scope')
            need(len(ended) < len(EXPORT_ORDER) and name == EXPORT_ORDER[len(ended)], 'serial_export_order')
            if phase == 'browser_image_begin':
                need(not streams and name not in ended and row.get('browser_image_encoding') == 'png-base64-chunks-v1', 'image_begin_once')
                need(type(row.get('browser_image_bytes')) is int and row['browser_image_bytes'] > 0, 'image_bytes')
                streams[name] = {'row': row, 'parts': []}
            elif phase == 'browser_image_chunk':
                need(name in streams and type(row.get('browser_image_index')) is int and row['browser_image_index'] == len(streams[name]['parts']), 'chunk_order')
                streams[name]['parts'].append(base64.b64decode(row['browser_image_base64'], validate=True))
            elif phase == 'browser_image_end':
                need(name in streams, 'end_without_begin'); stream = streams.pop(name); raw = b''.join(stream['parts']); begin = stream['row']
                need(row.get('browser_image_complete') is True and type(row.get('browser_image_chunks')) is int
                     and type(row.get('browser_image_bytes')) is int and row['browser_image_chunks'] == len(stream['parts'])
                     and row.get('browser_image_bytes') == len(raw) == begin['browser_image_bytes']
                     and row.get('browser_image_sha256') == hashlib.sha256(raw).hexdigest() == begin.get('browser_image_sha256')
                     and raw.startswith(b'\x89PNG\r\n\x1a\n'), 'image_integrity'); ended[name] = raw
            else:
                need(False, 'unknown_image_phase')
        elif phase == 'browser_preview_case_result':
            need(capture == len(CAPTURE_ORDER) and ready == bitmap == 1 and not streams and set(ended) == FILES, 'case_after_complete_exports')
            case += 1; need(case == 1 and row.get('browser_preview_steps_complete') is True, 'case_incomplete')
        else:
            need(False, 'unknown_phase')
    need(ready == bitmap == case == 1 and copy_requests == {'page.png', 'overview.png'}
         and not streams and set(ended) == FILES, 'full_finite_case_required')
    return {'images': ended, 'structural_case_complete': True, 'visual_qualification': False,
            'limits': 'PNG decoding and actual page/thumbnail visual review still required; no keyboard, performance or production acceptance'}
