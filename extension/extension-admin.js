// Browser-supported extension management. The authenticated dispatcher must supply
// an action lifetime check; this module never grants itself a permission or retries prompts.
async function runExtensionAdmin(args,{api=chrome,check}={}) {
 if(typeof check!=='function')throw new Error('Extension management requires an authenticated action.');
 await check();
 if(!args||typeof args!=='object'||Array.isArray(args))throw new Error('Extension management requires an options object.');
 const {op,extension_id:id,enabled,expected_enabled:expected}=args;
 const keys={list:['op'],set_enabled:['op','extension_id','enabled','expected_enabled'],request_install:['op','extension_id'],uninstall:['op','extension_id']};
 if(typeof op!=='string'||!Object.hasOwn(keys,op))throw new Error('Unknown extension management operation.');
 if(Object.keys(args).some(key=>!keys[op].includes(key)))throw new Error('Unexpected option for extension management operation.');
 if(op!=='list'&&(typeof id!=='string'||id.length!==32||/[^a-p]/.test(id)))throw new Error('An exact Chrome extension ID is required.');
 if(op==='set_enabled'&&(typeof enabled!=='boolean'||(Object.hasOwn(args,'expected_enabled')&&typeof expected!=='boolean')))
  throw new Error('enabled and, if provided, expected_enabled must be booleans.');
 const self=api.runtime.id;
 if(op!=='list'&&id===self)throw new Error('The Browser Bridge cannot manage itself.');
 const granted=await api.permissions.contains({permissions:['management']});
 await check();
 const inScope=extension=>extension.type==='extension'&&extension.id!==self&&
  (extension.installType==='normal'||extension.installType==='development');
 const describe=extension=>({id:extension.id,name:extension.name,version:extension.version,enabled:extension.enabled,
  install_type:extension.installType,can_enable:inScope(extension)&&extension.mayEnable!==false,
  can_disable:inScope(extension)&&extension.mayDisable===true,can_uninstall:inScope(extension)&&extension.mayDisable===true});
 if(op==='request_install') {
  if(granted) {
   const installed=(await api.management.getAll()).find(extension=>extension.id===id);
   await check();
   if(installed)return {status:'already_installed',extension:describe(installed)};
  }
  const store='https://chromewebstore.google.com',url=`${store}/detail/${id}`;
  const listingPath=new RegExp(`^/detail/(?:[^/]+/)?${id}/?$`);
  const sameListing=value=>{
   try{const candidate=new URL(value);return candidate.origin===store&&listingPath.test(candidate.pathname);}
   catch{return false;}
  };
  // The Store redirects short ID links to its canonical, slugged listing URL.
  const existing=(await api.tabs.query({url:`${store}/detail/*`})).find(tab=>Number.isSafeInteger(tab.id)&&
   (sameListing(tab.url)||sameListing(tab.pendingUrl)));
  await check();
  const tab=existing||await api.tabs.create({url,active:false});
  await check();
  if(!Number.isSafeInteger(tab?.id))throw new Error('Store tab creation status unknown. Check open tabs before trying again.');
  return {status:existing?'store_page_already_open':'store_page_opened',extension_id:id,tab_id:tab.id,url,requires_user_approval:true};
 }
 if(!granted)return {status:'approval_required',permission:'management'};
 if(op==='list') {
  const installed=await api.management.getAll();
  await check();
  return {status:'listed',extensions:installed.filter(extension=>extension.type==='extension').map(describe)};
 }
 const current=await api.management.get(id);
 await check();
 if(current?.id!==id||!inScope(current))throw new Error('Only other, user-installed browser extensions can be changed.');
 if(op==='set_enabled') {
  if(expected!==undefined&&current.enabled!==expected)return {status:'state_conflict',extension:describe(current)};
  if(current.enabled===enabled)return {status:'unchanged',extension:describe(current)};
  if((enabled&&current.mayEnable===false)||(!enabled&&current.mayDisable!==true))
   throw new Error('Browser policy does not allow this change.');
  // Chrome may require a user gesture or its own permission prompt. Preserve that result.
  await check();
  await api.management.setEnabled(id,enabled);
  await check();
  const updated=await api.management.get(id);
  await check();
  return {status:updated.enabled===enabled?'updated':'state_conflict',extension:describe(updated)};
 }
 if(current.mayDisable!==true)throw new Error('Browser policy does not allow this extension to be uninstalled.');
 await check();
 await api.management.uninstall(id,{showConfirmDialog:true});
 await check();
 const remaining=(await api.management.getAll()).find(extension=>extension.id===id);
 await check();
 return remaining?{status:'still_installed',extension:describe(remaining)}:{status:'uninstalled',extension_id:id};
}
