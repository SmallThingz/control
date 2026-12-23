'use strict';
const params=new URLSearchParams(location.search);
let activeUI;
async function showUI(){
 const previous=activeUI;
 try{
  activeUI=await mountUserscriptUI(document.querySelector('#custom-ui'),params.get('id'),params.get('site')||undefined,'page',{
   back:()=>{const url=new URL('manager.html',location.href);url.searchParams.set('script_id',params.get('id'));location.href=url.href;},refresh:showUI
  });
  previous?.close();
  document.title=activeUI.name+' settings';document.querySelector('#error').hidden=true;
 }catch(error){const el=document.querySelector('#error');el.textContent=error.message;el.hidden=false;}
}
void showUI();
