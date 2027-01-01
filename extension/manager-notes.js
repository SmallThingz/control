// Keep the first error, otherwise the first warning, in insertion order.
export function preferredIssue(first,next){
 if(!next?.level||first?.level==='error')return first;
 return next.level==='error'?next:first??next;
}

export function indexIssues(notes){
 const byScript=new Map();
 for(const note of notes){
  const {id,level}=note;
  if(level)byScript.set(id,preferredIssue(byScript.get(id),note));
 }
 return byScript;
}
