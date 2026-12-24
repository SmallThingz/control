import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
const policy=Function('managedUISettings',readFileSync(new URL('../browser-policy.js',import.meta.url),'utf8')+'\nreturn BrowserPolicy')(pkg=>pkg.settings);
const pkg=(data,origin='all-websites',settings={})=>({origin,settings,files:[{path:'browser-policy.json',source:JSON.stringify({version:1,...data})}]});
const base={requestHeaders:{'User-Agent':'Control/1',Referer:null},blockWorkers:true,deny:['camera']};
const scoped=pkg({default:base},'https://test.example:8181');
const rules=policy.compile(scoped).rules;
assert.equal(rules.length,2);
const filter=new RegExp(rules[0].condition.regexFilter);
assert(filter.test('https://test.example:8181/x'));
assert(!filter.test('https://test.example:81810/x'));
assert(!filter.test('https://testXexample:8181/x'));
assert(!filter.test('http://test.example:8181/x'));
assert(rules[0].condition.resourceTypes.includes('main_frame'));
assert.equal(rules[0].action.requestHeaders[1].operation,'remove');
assert.equal(rules[1].action.responseHeaders[0].value,"worker-src 'none'");
assert.throws(()=>policy.compile(pkg({default:{requestHeaders:{Cookie:'session'}}})));
assert.throws(()=>policy.compile(pkg({default:{requestHeaders:{'User-Agent':'x\r\nInjected: yes'}}})));
assert.throws(()=>policy.compile(pkg({privacy:{networkPredictionEnabled:false}},'https://example.org')));
const settings={enabled:true,features:{network:true},sites:{'test.example':{enabled:false}}};
const all=pkg({settings:true,privacy:{networkPredictionEnabled:false},features:{network:base}},'all-websites',settings);
assert.deepEqual(policy.compile(all).rules[0].condition.excludedRequestDomains,['test.example']);
settings.enabled=false;
assert.deepEqual(policy.compile(all).rules,[]);
settings.enabled=true;
let enabled=true,stored={},active=[{id:23}],value=true;
const hook={addListener(){}};
const browser={permissions:{onAdded:hook,onRemoved:hook},storage:{onChanged:hook,local:{get:async()=>stored,set:async obj=>Object.assign(stored,obj)}},
 privacy:{network:{networkPredictionEnabled:{get:async()=>({value}),set:async o=>{value=o.value},clear:async()=>{value=true}}}},
 declarativeNetRequest:{getDynamicRules:async()=>active,updateDynamicRules:async({removeRuleIds,addRules=[]})=>{
  active=active.filter(r=>!removeRuleIds.includes(r.id)).concat(addRules);
 }}};
const sync=policy.install(browser,{policySources:async()=>enabled?[all]:[]});
await sync.sync();assert.equal(active.length,3);assert.equal(value,false);
enabled=false;await sync.sync();assert.deepEqual(active,[{id:23}]);assert.equal(value,true);
