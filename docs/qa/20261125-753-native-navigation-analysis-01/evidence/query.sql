-- Future native trace only. No baked PID/UPID/TID.
SELECT hex(section) AS section,hex(payload) AS payload FROM (
SELECT 'schema_counter' AS section,json_group_array(json_object('name',name,'type',type)) AS payload FROM pragma_table_info('counter')
UNION ALL
SELECT 'schema_perf_counter_track' AS section,json_group_array(json_object('name',name,'type',type)) AS payload FROM pragma_table_info('perf_counter_track')
UNION ALL
SELECT 'schema_stack_profile_symbol' AS section,json_group_array(json_object('name',name,'type',type)) AS payload FROM pragma_table_info('stack_profile_symbol')
UNION ALL
SELECT 'schema_stack_profile_mapping' AS section,json_group_array(json_object('name',name,'type',type)) AS payload FROM pragma_table_info('stack_profile_mapping')
UNION ALL
SELECT 'schema_stack_profile_frame' AS section,json_group_array(json_object('name',name,'type',type)) AS payload FROM pragma_table_info('stack_profile_frame')
UNION ALL
SELECT 'schema_stack_profile_callsite' AS section,json_group_array(json_object('name',name,'type',type)) AS payload FROM pragma_table_info('stack_profile_callsite')
UNION ALL
SELECT 'schema_perf_sample' AS section,json_group_array(json_object('name',name,'type',type)) AS payload FROM pragma_table_info('perf_sample')
UNION ALL
SELECT 'metadata' AS section, json_group_array(json_object('name',name,'int_value',int_value,'str_value',str_value)) AS payload FROM metadata
UNION ALL
SELECT 'process' AS section, json_group_array(json_object('upid',upid,'pid',pid,'uid',uid,'name',name,'cmdline',cmdline,'start_ts',start_ts,'end_ts',end_ts,'machine_id',machine_id)) AS payload FROM process
UNION ALL
SELECT 'thread' AS section, json_group_array(json_object('utid',utid,'tid',tid,'upid',upid,'name',name,'is_main_thread',is_main_thread,'start_ts',start_ts,'end_ts',end_ts,'machine_id',machine_id)) AS payload FROM thread
UNION ALL
SELECT 'perf_session' AS section, json_group_array(json_object('id',id,'cmdline',cmdline,'perf_session_id',perf_session_id)) AS payload FROM perf_session
UNION ALL
SELECT 'stats' AS section, json_group_array(json_object('name',name,'idx',idx,'severity',severity,'source',source,'value',value,'description',description)) AS payload FROM stats
UNION ALL
SELECT 'clock_snapshot' AS section, json_group_array(json_object('ts',ts,'clock_id',clock_id,'clock_name',clock_name,'clock_value',clock_value,'snapshot_id',snapshot_id,'machine_id',machine_id)) AS payload FROM clock_snapshot
UNION ALL
SELECT 'trace_bounds' AS section, json_group_array(json_object('start_ts',start_ts,'end_ts',end_ts)) AS payload FROM trace_bounds
UNION ALL
SELECT 'perf_sample' AS section, json_group_array(json_object('id',id,'ts',ts,'utid',utid,'cpu',cpu,'cpu_mode',cpu_mode,'callsite_id',callsite_id,'unwind_error',unwind_error,'perf_session_id',perf_session_id)) AS payload FROM perf_sample
UNION ALL
SELECT 'stack_profile_callsite' AS section, json_group_array(json_object('id',id,'depth',depth,'parent_id',parent_id,'frame_id',frame_id)) AS payload FROM stack_profile_callsite
UNION ALL
SELECT 'stack_profile_frame' AS section, json_group_array(json_object('id',id,'name',name,'mapping',mapping,'rel_pc',rel_pc,'symbol_set_id',symbol_set_id,'deobfuscated_name',deobfuscated_name)) AS payload FROM stack_profile_frame
UNION ALL
SELECT 'stack_profile_mapping' AS section, json_group_array(json_object('id',id,'build_id',build_id,'exact_offset',exact_offset,'start_offset',start_offset,'start',start,'end',end,'load_bias',load_bias,'name',name)) AS payload FROM stack_profile_mapping
UNION ALL
SELECT 'stack_profile_symbol' AS section, json_group_array(json_object('id',id,'symbol_set_id',symbol_set_id,'name',name,'source_file',source_file,'line_number',line_number)) AS payload FROM stack_profile_symbol
UNION ALL
SELECT 'perf_counter_track' AS section, json_group_array(json_object('id',id,'name',name,'type',type,'perf_session_id',perf_session_id,'cpu',cpu,'is_timebase',is_timebase,'source_arg_set_id',source_arg_set_id,'machine_id',machine_id)) AS payload FROM perf_counter_track
UNION ALL
SELECT 'counter' AS section, json_group_array(json_object('id',id,'ts',ts,'track_id',track_id,'value',value,'arg_set_id',arg_set_id)) AS payload FROM counter WHERE track_id IN (SELECT id FROM perf_counter_track)
UNION ALL
SELECT 'args_all', json_group_array(json_object('arg_set_id',arg_set_id,'flat_key',flat_key,'key',key,'int_value',int_value,'string_value',string_value,'real_value',real_value,'value_type',value_type)) FROM args
);
