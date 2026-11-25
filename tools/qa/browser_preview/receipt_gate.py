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
BASE_PHASES = {'physical_artifacts_verified', 'physical_float_launch_armed',
               'physical_float_window_observed', 'physical_float_before_visible'}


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
    streams = {}; ended = {}; sequence = -1; ready = bitmap = case = 0; copy_requests = set()
    for row in rows:
        need(all(row.get(k) == v for k, v in expected_identity.items()), 'row_identity')
        seq = row.get('qa_sequence'); need(type(seq) is int and seq > sequence, 'sequence_missing_duplicate_regression'); sequence = seq
        phase = row.get('qa_phase')
        if phase in BASE_PHASES:
            continue
        need(row.get('browser_preview_nonce') == nonce, 'row_nonce')
        if phase == 'browser_preview_copy_requested':
            name = row.get('browser_preview_image'); need(name in {'page.png', 'overview.png'} and name not in copy_requests, 'copy_scope_once')
            need(type(row.get('browser_preview_task')) is int and row['browser_preview_task'] == final.get('browser_task_id'), 'copy_task')
            need(isinstance(row.get('browser_preview_window_rect'), str), 'copy_rect'); copy_requests.add(name)
        elif phase == 'browser_preview_page_ready':
            ready += 1; need(ready == 1 and row.get('browser_preview_url') == 'https://example.com/'
                and row.get('browser_preview_secure_public_state') is True and row.get('browser_preview_visual_callback') is True and all(type(row.get(k)) is int and row[k] > 0
                for k in ('browser_preview_renderer_width', 'browser_preview_renderer_height')), 'page_evidence')
        elif phase == 'browser_preview_bitmap_observed':
            bitmap += 1; need(bitmap == 1 and ready == 1 and row.get('browser_preview_bitmap_branch') is True
                and row.get('browser_preview_fallback') is False and type(row.get('browser_preview_bitmap_width')) is int and row['browser_preview_bitmap_width'] == 256
                and type(row.get('browser_preview_bitmap_height')) is int and 0 < row['browser_preview_bitmap_height'] <= 256, 'bitmap_evidence')
        elif phase.startswith('browser_image_'):
            name = row.get('browser_preview_image'); need(name in FILES, 'fixed_image_scope')
            if phase == 'browser_image_begin':
                need(name not in streams and name not in ended and row.get('browser_image_encoding') == 'png-base64-chunks-v1', 'image_begin_once')
                need(type(row.get('browser_image_bytes')) is int and row['browser_image_bytes'] > 0, 'image_bytes')
                streams[name] = {'row': row, 'parts': []}
            elif phase == 'browser_image_chunk':
                need(name in streams and type(row.get('browser_image_index')) is int and row['browser_image_index'] == len(streams[name]['parts']), 'chunk_order')
                streams[name]['parts'].append(base64.b64decode(row['browser_image_base64'], validate=True))
            elif phase == 'browser_image_end':
                need(name in streams, 'end_without_begin'); stream = streams.pop(name); raw = b''.join(stream['parts']); begin = stream['row']
                need(row.get('browser_image_complete') is True and row.get('browser_image_chunks') == len(stream['parts'])
                     and row.get('browser_image_bytes') == len(raw) == begin['browser_image_bytes']
                     and row.get('browser_image_sha256') == hashlib.sha256(raw).hexdigest() == begin.get('browser_image_sha256')
                     and raw.startswith(b'\x89PNG\r\n\x1a\n'), 'image_integrity'); ended[name] = raw
            else:
                need(False, 'unknown_image_phase')
        elif phase == 'browser_preview_case_result':
            case += 1; need(case == 1 and row.get('browser_preview_steps_complete') is True, 'case_incomplete')
        else:
            need(False, 'unknown_phase')
    need(ready == bitmap == case == 1 and copy_requests == {'page.png', 'overview.png'}
         and not streams and set(ended) == FILES, 'full_finite_case_required')
    return {'images': ended, 'structural_case_complete': True, 'visual_qualification': False,
            'limits': 'PNG decoding and actual page/thumbnail visual review still required; no keyboard, performance or production acceptance'}
