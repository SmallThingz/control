function createControl(call,help,extras={}){
 const checked=r=>{if(r.state!=='completed'||r.error)throw Error(JSON.stringify(r));return r.result};
 return Object.freeze({call,help,checked,
  tabs:()=>call('list_tabs'),status:()=>call('bridge_status'),
  open:url=>call('open_tab',{url}),snapshot:(args={})=>call('snapshot',args),
  reload:(args={})=>call('reload',args),click:args=>call('click',args),
  fill:args=>call('fill',args),scroll:args=>call('scroll',args),
  evaluate:(fn,target_token)=>call('evaluate_script',{function:typeof fn==='function'?String(fn):fn,...(target_token?{target_token}:{})}),
  ...extras});
}
