import assert from 'node:assert/strict';
import {test} from 'node:test';
import {indexIssues,preferredIssue} from '../manager-notes.js';

test('manager keeps the first error or earliest warning per script',()=>{
 const levels=[undefined,'warning','error'];
 for(const a of levels)for(const b of levels)for(const c of levels){
  const live=[{id:1,level:a},{id:2,level:'error'},{id:1,level:b}],stored={id:1,level:c};
  const issues=indexIssues(live);
  const candidates=[live[0],live[2],stored].filter(n=>n.level);
  assert.equal(preferredIssue(issues.get(1),stored),candidates.find(n=>n.level==='error')??candidates[0]);
  assert.equal(issues.get(2),live[1]);
 }
});
