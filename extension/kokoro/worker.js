'use strict';
importScripts('../vendor/kokoro/kokoro.js','engine.js');
const TTS_VOICES=[
 ['kokoro','af_heart','Heart'],['kokoro','af_bella','Bella'],['kokoro','af_nova','Nova'],['kokoro','af_sarah','Sarah'],
 ['kokoro','af_alloy','Alloy'],['kokoro','af_aoede','Aoede'],['kokoro','af_jessica','Jessica'],['kokoro','af_kore','Kore'],
 ['kokoro','af_nicole','Nicole'],['kokoro','af_river','River'],['kokoro','af_sky','Sky'],['kokoro','am_adam','Adam'],
 ['kokoro','am_michael','Michael'],['kokoro','am_onyx','Onyx'],['kokoro','am_echo','Echo'],['kokoro','am_eric','Eric'],
 ['kokoro','am_fenrir','Fenrir'],['kokoro','am_liam','Liam'],['kokoro','am_puck','Puck'],['kokoro','am_santa','Santa'],
 ['kokoro','bf_alice','Alice'],['kokoro','bf_emma','Emma'],['kokoro','bf_isabella','Isabella'],['kokoro','bf_lily','Lily'],
 ['kokoro','bm_daniel','Daniel'],['kokoro','bm_fable','Fable'],['kokoro','bm_george','George'],['kokoro','bm_lewis','Lewis'],
];
const engine=createBrowserKokoro();
const instance=crypto.randomUUID();
self.onmessage=async({data})=>{
 const id=data?.id;
 try{
  if(data.release===true){await engine.release();self.postMessage({id,released:true});return}
  const wav=await engine.speech(data.input);
  self.postMessage({id,wav,state:{...engine.status(),instance}},[wav]);
 }catch(e){self.postMessage({id,error:String(e?.message||e),state:{...engine.status(),instance}})}
};
