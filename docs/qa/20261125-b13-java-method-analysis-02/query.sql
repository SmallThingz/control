SELECT hex(json_object(
 'slices',(SELECT json_group_array(json_object('id',id,'ts',ts,'dur',dur,'depth',depth,'parent_id',parent_id,'track_id',track_id,'name',name)) FROM slice),
 'tracks',(SELECT json_group_array(json_object('id',id,'utid',utid,'upid',upid,'type',type,'name',name)) FROM __intrinsic_track),
 'threads',(SELECT json_group_array(json_object('utid',utid,'tid',tid,'name',name,'upid',upid,'is_main_thread',is_main_thread)) FROM thread),
 'processes',(SELECT json_group_array(json_object('upid',upid,'pid',pid,'name',name)) FROM process),
 'stats_nonzero',(SELECT json_group_array(json_object('name',name,'idx',idx,'severity',severity,'source',source,'value',value)) FROM stats WHERE value!=0)
)) AS payload
