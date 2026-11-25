"""Source-derived strict visible/owned window guard; no device calls on import.
Derived from 92dcfbdb CM guard + 7aff386d exact USB non-channel sink rule.
Only binding/421 tuple/launch-caller parameters and sink classification changed.
"""
import re
PACKAGE = 'app.smallthingz.control.uiqa.cloud'
COMPONENT = PACKAGE + '/dev.aicore.app.phone.PhoneActivity'

def need(ok, code):
    if not ok: raise ValueError(code)

require = need

def unique(pattern, raw, code):
    matches = re.findall(pattern, raw, re.M)
    need(len(matches) == 1, code)
    return matches[0]

def rectangles(text):
    return [tuple(map(int, row)) for row in re.findall(r'\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]', text)]

def overlaps(a, b):
    return max(a[0],b[0]) < min(a[2],b[2]) and max(a[1],b[1]) < min(a[3],b[3])

def classify_input_rows(rows, component):
    """Retain app rows; recognize only Android's non-channel system input sink."""
    sinks = [r for r in rows if ' ActivityRecordInputSink ' in r]
    require(len(sinks) <= 1, 'multiple_system_input_sinks')
    for row in sinks:
        require(re.match(r'^\s*\d+: name=[0-9a-f]+ ActivityRecordInputSink ' + re.escape(component) + r',', row) is not None, 'sink_name')
        for name, value in [('displayId', '0'), ('ownerUid', '1000'), ('globalScale', '0'), ('dispatchingTimeout', '0ms'), ('token', '0x0')]:
            require(re.findall(r'(?<![.\w])' + name + r'=([^, ]+)', row) == [value], 'sink_' + name)
        require(re.findall(r'\binputConfig=([^,]+)', row) == ['NO_INPUT_CHANNEL | NOT_FOCUSABLE'], 'sink_flags')
        frame = re.findall(r'\bframe=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]', row)
        require(len(frame) == 1 and frame[0][:2] == frame[0][2:], 'sink_nonempty_frame')
    return [r for r in rows if r not in sinks]

def parse_state(raw, identity, need):
    uid = identity['uid']
    TASK, ACTIVITY, PID = identity['task'], identity['activity'], identity['pid']
    FRAME = LOGICAL = (40, 300, 1040, 1900)
    activities, windows, displays, inputs = (raw[k] for k in ('activities','windows','displays','input'))
    records = set(re.findall(r'ActivityRecord\{([0-9a-f]+) u(\d+) ('+re.escape(PACKAGE)+r'/[A-Za-z0-9_.$]+) t(\d+)[^}]*\}', activities))
    need(records == {(ACTIVITY,'0',COMPONENT,str(TASK))}, 'qa_activity_changed_or_multiple')
    task_heads = [s.strip() for s in activities.splitlines() if '* Task{' in s
                  and (PACKAGE in s or re.search(r'#'+str(TASK)+r'\b', s))]
    need(task_heads, 'qa_task_missing')
    for head in task_heads:
        need(re.search(r'#'+str(TASK)+r'\b', head) and 'A='+str(uid)+':'+PACKAGE in head
             and re.search(r'\bU=0\b',head) and 'visible=true' in head
             and 'visibleRequested=true' in head and 'mode=freeform' in head
             and re.search(r'\bsz=1\b',head), 'qa_task_hidden_or_changed')
    start = unique(r'^([ \t]*\* Hist\s+#0: ActivityRecord\{'+ACTIVITY+r' u0 '+re.escape(COMPONENT)+r' t'+str(TASK)+r'\}[^\n]*)$', activities, 'owned_history_record_missing')
    block = activities[activities.index(start)+len(start):]
    block = re.split(r'\n[ \t]*\* (?:Hist|Task)\b',block, maxsplit=1)[0]
    need(not re.search(r'\* Hist\s+#\d+:',block), 'foreign_activity_in_task')
    need('launchedFromUid=2000 launchedFromPackage=com.android.shell launchedFromFeature=null userId=0' in block
         and 'rootOfTask=true' in block and 'state=RESUMED' in block
         and 'mVisibleRequested=true' in block, 'activity_provenance_or_visibility')
    config = unique(r'^\s*mOverrideConfig=(.+)$',block,'activity_configuration_missing')
    need(re.search(r'\b421dpi\b',config) and 'mWindowingMode=freeform' in config
         and re.search(r'mBounds=Rect\(40,\s*300\s*-\s*1040,\s*1900\)',config), 'logical_configuration_changed')
    focus = unique(r'^\s*mCurrentFocus=Window\{([0-9a-f]+) u0 '+re.escape(COMPONENT)+r'\}\s*$',displays,'qa_not_current_focus')
    need(len(re.findall(r'mCurrentFocus=',displays)) == 1
         and re.findall(r'\bmDisplayRotation=ROTATION_(0|90|180|270)\b',displays) == ['0'], 'focus_or_rotation_ambiguous')
    sections = re.split(r'(?=^[ \t]*Window #\d+ Window\{)',windows,flags=re.M)[1:]
    selected = [b for b in sections if COMPONENT in b.splitlines()[0]]
    need(len(selected) == 1, 'qa_window_missing_or_multiple')
    window = selected[0]
    need(re.search(r'Window\{'+re.escape(focus)+r' u0 '+re.escape(COMPONENT)+r'\}',window.splitlines()[0]), 'focus_window_changed')
    for key in ('mHasSurface','isOnScreen','isVisible'):
        need(unique(r'\b'+key+r'=(true|false)\b',window,'window_'+key+'_unknown') == 'true', 'window_not_visible')
    need(unique(r'\bmViewVisibility=(0x[0-9a-fA-F]+|\d+)\b',window,'view_visibility_unknown') in ('0','0x0'), 'view_hidden')
    need(not re.search(r'\b(?:mDestroying|mRemoved|mAnimatingExit|isSecure|mHidden|mHiddenByPolicy)=true\b',window), 'unsafe_window_state')
    flags = unique(r'(?<!\w)fl=([^\n}]+)',window,'window_flags_unknown')
    flags = re.split(r'\s+[a-zA-Z]\w*=',flags,maxsplit=1)[0].strip()
    if re.fullmatch(r'0x[0-9a-fA-F]+',flags):
        need(int(flags,16) & (0x8|0x10|0x400|0x2000|0x20000) == 0, 'unsafe_window_flags')
    else:
        need(re.fullmatch(r'[A-Z][A-Z0-9_| ]*',flags), 'window_flags_unrecognized')
        need(not set(re.findall('[A-Z_]+',flags)) & {'NOT_FOCUSABLE','NOT_TOUCHABLE','FULLSCREEN','SECURE','ALT_FOCUSABLE_IM'}, 'unsafe_window_flags')
    lines = re.findall(r'^\s*\d+: name=.+$',inputs,re.M)
    own = [r for r in lines if COMPONENT in r]
    retained = classify_input_rows(own, COMPONENT)
    lines = [r for r in lines if r not in own or r in retained]
    need(lines, 'input_windows_missing')
    parsed = []
    for line in lines:
        name = unique(r'\bname=(.*?), id=',line,'input_name_unknown')
        display = int(unique(r'\bdisplayId=(\d+)',line,'input_display_unknown'))
        frame = rectangles(unique(r'\bframe=(.*?), globalScale=',line,'input_frame_unknown'))
        need(len(frame) == 1, 'input_frame_unrecognized')
        config = unique(r'\binputConfig=(.*?), miuiFlags=',line,'input_config_unknown').strip()
        region_text = unique(r'\btouchableRegion=(.*?), ownerPid=',line,'input_region_unknown')
        regions = rectangles(region_text)
        need(regions or region_text.strip() == '<empty>', 'input_region_unrecognized')
        parsed.append(dict(name=name,display=display,frame=frame[0],config=config,regions=regions,line=line))
    targets = [i for i,row in enumerate(parsed) if PACKAGE in row['name']]
    need(len(targets) == 1, 'qa_input_window_missing_or_multiple')
    index = targets[0]; target = parsed[index]; line = target['line']
    need(target['name'] == focus+' '+COMPONENT and target['display'] == 0 and target['frame'] == FRAME, 'physical_frame_or_window_changed')
    need(target['config'] in ('','TRUSTED_OVERLAY'), 'input_not_focusable_or_visible')
    need(unique(r'\bownerUid=(\d+)',line,'input_uid_unknown') == str(uid)
         and unique(r'\bownerPid=(\d+)',line,'input_pid_unknown') == str(PID), 'input_owner_changed')
    need(unique(r'\balpha=([^,]+)',line,'input_alpha_unknown') in ('1','1.0')
         and unique(r'\bglobalScale=([^,]+)',line,'input_scale_unknown') in ('1','1.0'), 'input_alpha_or_scale_changed')
    need('applicationInfo.name=ActivityRecord{'+ACTIVITY+' u0 '+COMPONENT+' t'+str(TASK)+'}' in line, 'input_activity_changed')
    need(target['regions'], 'owned_touchable_region_missing')
    for row in parsed[:index]:
        if row['display'] == 0 and not re.search(r'\bNOT_VISIBLE\b',row['config']):
            need(not any(overlaps(r,FRAME) for r in [row['frame'],*row['regions']]), 'overlay_intersects_qa')
    return dict(task=TASK,activity=ACTIVITY,uid=uid,pid=PID,focus_window=focus,frame=list(FRAME),
                logical=list(LOGICAL),density=421,rotation=0,window_flags=flags,
                input_config=target['config'],touchable_regions=[list(r) for r in target['regions']])
