import {EditorState,Compartment,Transaction} from '@codemirror/state';
import {EditorView,keymap,lineNumbers,drawSelection,dropCursor,highlightActiveLine,highlightActiveLineGutter,highlightSpecialChars,rectangularSelection} from '@codemirror/view';
import {defaultKeymap,history,historyKeymap,indentWithTab} from '@codemirror/commands';
import {syntaxHighlighting,HighlightStyle,bracketMatching,foldGutter,foldKeymap,indentOnInput,indentUnit} from '@codemirror/language';
import {autocompletion,completionKeymap,closeBrackets,closeBracketsKeymap,completeAnyWord} from '@codemirror/autocomplete';
import {searchKeymap,highlightSelectionMatches} from '@codemirror/search';
import {setDiagnostics as diagnosticsEffect,lintGutter,lintKeymap} from '@codemirror/lint';
import {javascript} from '@codemirror/lang-javascript';
import {css} from '@codemirror/lang-css';
import {html} from '@codemirror/lang-html';
import {json} from '@codemirror/lang-json';
import {markdown} from '@codemirror/lang-markdown';
import {tags} from '@lezer/highlight';

const empty=Object.freeze([]),maxModels=8;
const languageFor=path=>{
 if(/\.(?:ts|tsx)$/i.test(path))return javascript({typescript:true,jsx:path.endsWith('.tsx')});
 if(/\.(?:js|mjs|cjs|jsx)$/i.test(path))return javascript({jsx:path.endsWith('.jsx')});
 if(/\.(?:json|jsonld)$/i.test(path))return json();
 if(/\.css$/i.test(path))return css();
 if(/\.html?$/i.test(path))return html();
 if(/\.(?:md|markdown)$/i.test(path))return markdown();
 return [];
};
const executable=path=>/\.(?:js|ts)$/.test(path)&&!path.endsWith('.d.ts');
const relativePath=(from,to)=>{
 const a=from.split('/').slice(0,-1),b=to.split('/');
 let i=0;while(i<a.length&&a[i]===b[i])i++;
 return (a.length===i?'./':'../'.repeat(a.length-i))+b.slice(i).join('/');
};
const syntax=HighlightStyle.define([
 {tag:[tags.keyword,tags.operatorKeyword,tags.controlKeyword,tags.definitionKeyword],class:'cm-syntax-keyword'},
 {tag:tags.comment,class:'cm-syntax-comment'},
 {tag:[tags.string,tags.special(tags.string),tags.regexp],class:'cm-syntax-string'},
 {tag:[tags.number,tags.bool,tags.null,tags.atom],class:'cm-syntax-literal'},
 {tag:[tags.typeName,tags.className,tags.tagName,tags.heading],class:'cm-syntax-type'},
 {tag:[tags.function(tags.variableName),tags.function(tags.propertyName)],class:'cm-syntax-function'},
 {tag:[tags.propertyName,tags.attributeName],class:'cm-syntax-property'},
 {tag:tags.invalid,class:'cm-syntax-invalid'}
]);
const baseTheme=EditorView.theme({
 '&':{height:'100%',backgroundColor:'var(--editor)',color:'var(--ink)',fontSize:'13px'},
 '.cm-scroller':{fontFamily:'var(--mono, monospace)',lineHeight:'21px',overflow:'auto'},
 '.cm-content':{padding:'8px 0 14px',caretColor:'var(--ink)'},
 '.cm-gutters':{backgroundColor:'var(--editor)',color:'var(--muted)',borderRight:'1px solid var(--line)'},
 '.cm-activeLine,.cm-activeLineGutter':{backgroundColor:'var(--hover)'},
 '.cm-cursor,.cm-dropCursor':{borderLeftColor:'var(--ink)'},
 '&.cm-focused .cm-selectionBackground,.cm-selectionBackground, .cm-content ::selection':{background:'var(--line)'},
 '.cm-tooltip,.cm-panels':{backgroundColor:'var(--panel)',color:'var(--ink)',borderColor:'var(--line)'},
 '.cm-tooltip-autocomplete ul li[aria-selected]':{backgroundColor:'var(--hover)',color:'var(--ink)'},
 '.cm-searchMatch,.cm-selectionMatch,.cm-matchingBracket':{backgroundColor:'var(--line)',color:'var(--ink)'},
 '.cm-foldPlaceholder':{backgroundColor:'var(--panel)',color:'var(--muted)',borderColor:'var(--line)'},
 '.cm-diagnostic':{borderLeftColor:'var(--ink)'}
});
function markerRange(doc,point){
 if(!Number.isSafeInteger(point?.line)||point.line<1||point.line>doc.lines)return null;
 const line=doc.line(point.line);
 const from=Math.min(line.to,line.from+(Number.isSafeInteger(point.column)?Math.max(0,point.column-1):0));
 return {from,to:Math.min(doc.length,from+(Number.isSafeInteger(point.length)?Math.max(0,point.length):0))};
}
export function createScriptEditor(host,{onChange=()=>{}}={}){
 if(!host)throw new TypeError('Userscript editor requires a host.');
 host.classList.add('script-editor');
 const models=new Map(),positions=new Map(),readOnlyCompartment=new Compartment(),labelCompartment=new Compartment();
 let active=null,editing=0,epoch=0;
 function suggestions(context){
  if(!active)return null;
  const before=context.state.doc.lineAt(context.pos),prefix=/(?:\bfrom|\bimport)\s*["']([.][^"'\s]*)$/.exec(context.state.doc.sliceString(before.from,context.pos))?.[1];
  if(prefix!==undefined){
   return {from:context.pos-prefix.length,options:active.files.filter(row=>row.path!==active.path&&executable(row.path))
    .map(row=>({label:relativePath(active.path,row.path),type:'file',detail:'Package file'})).filter(row=>row.label.startsWith(prefix))};
  }
  return completeAnyWord(context);
 }
 function stateFor(source,path,readonly){
  return EditorState.create({doc:source,extensions:[
   languageFor(path),baseTheme,syntaxHighlighting(syntax),lineNumbers(),highlightSpecialChars(),
   history(),drawSelection(),dropCursor(),rectangularSelection(),EditorState.allowMultipleSelections.of(true),
   highlightActiveLine(),highlightActiveLineGutter(),foldGutter(),bracketMatching(),indentOnInput(),
   indentUnit.of('  '),EditorState.tabSize.of(2),closeBrackets(),autocompletion({override:[suggestions]}),
   highlightSelectionMatches(),lintGutter(),
   keymap.of([...closeBracketsKeymap,...completionKeymap,...defaultKeymap,...historyKeymap,...searchKeymap,...foldKeymap,...lintKeymap,indentWithTab]),
   readOnlyCompartment.of([EditorState.readOnly.of(readonly),EditorView.editable.of(!readonly)]),
   labelCompartment.of(EditorView.contentAttributes.of({'aria-label':'Source editor: '+path,'aria-readonly':String(readonly)})),
   EditorView.updateListener.of(update=>{
    if(!update.docChanged||editing||!active)return;
    const own=active,revision=++epoch,value=update.state.doc.toString();
    queueMicrotask(()=>{if(own===active&&revision===epoch)onChange(value);});
   }),
  ]});
 }
 const view=new EditorView({parent:host,state:stateFor('','userscript.js',true)});
 function setValue(value){
  if(!active||view.state.doc.toString()===value)return;
  ++epoch;editing++;
  try{view.dispatch({changes:{from:0,to:view.state.doc.length,insert:value},annotations:Transaction.addToHistory.of(false)});}
  finally{editing--;}
 }
 function setReadOnly(value){
  if(!active||active.readonly===!!value)return;
  active.readonly=!!value;
  view.dispatch({effects:[readOnlyCompartment.reconfigure([EditorState.readOnly.of(!!value),EditorView.editable.of(!value)]),
   labelCompartment.reconfigure(EditorView.contentAttributes.of({'aria-label':'Source editor: '+active.path,'aria-readonly':String(!!value)}))]});
 }
 function open({key='',path='userscript.js',source='',files=empty,readOnly=false}={}){
  const id=JSON.stringify([key,path]);
  if(active?.id!==id){
   ++epoch;
   if(active){
    active.state=view.state;positions.set(active.id,{selection:view.state.selection,top:view.scrollDOM.scrollTop,left:view.scrollDOM.scrollLeft});
    models.delete(active.id);models.set(active.id,active);
   }
   active=models.get(id)??{id,path,readonly:!!readOnly,state:stateFor(source,path,!!readOnly)};
   models.delete(id);
   active.files=files;
   view.setState(active.state);setValue(source);
   const saved=positions.get(id);
   if(saved){
    const selection=saved.selection.main;
    view.dispatch({selection:{anchor:Math.min(view.state.doc.length,selection.anchor),head:Math.min(view.state.doc.length,selection.head)}});
    view.scrollDOM.scrollTop=saved.top;view.scrollDOM.scrollLeft=saved.left;
   }
   while(models.size>maxModels-1)models.delete(models.keys().next().value);
  }else{active.files=files;setValue(source);}
  setReadOnly(readOnly);
 }
 function setDiagnostics(items){
  if(!active||active.items===items)return;
  active.items=items;
  const markers=[];
  for(const item of items??[]){
   if(item.disableJump||typeof item.message!=='string')continue;
   const range=markerRange(view.state.doc,item);if(!range)continue;
   markers.push({...range,severity:item.severity==='warning'?'warning':'error',message:item.message.slice(0,512)});
  }
  view.dispatch(diagnosticsEffect(view.state,markers));
 }
 function reveal(point){
  if(!active)return false;
  const range=markerRange(view.state.doc,point);if(!range)return false;
  view.dispatch({selection:{anchor:range.from,head:range.to},effects:EditorView.scrollIntoView(range.from,{y:'center'})});view.focus();return true;
 }
 function dispose(){++epoch;active=null;models.clear();positions.clear();view.destroy();}
 return Object.freeze({open,getValue:()=>active?view.state.doc.toString():'',setValue,setReadOnly,setDiagnostics,reveal,focus:()=>view.focus(),dispose});
}
